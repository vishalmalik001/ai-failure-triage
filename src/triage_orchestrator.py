"""
Triage orchestrator.

Triggered by a CloudWatch alarm (via SNS). When the alarm enters the ALARM state it:
  1. builds a question for the Bedrock agent from the alarm details,
  2. asks the agent to investigate (the agent calls cloudopssupport.py for log lookups),
  3. stores the answer in DynamoDB so the history can be searched later,
  4. publishes a short summary to a notification topic for the on-call team.

The notification topic is separate from the alarm topic on purpose. If the two were the
same, the summary would trigger this function again and loop forever.
"""

import json
import logging
import os
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Optional

logger = logging.getLogger()
logger.setLevel(logging.INFO)

NO_ANSWER = "(the agent returned no answer)"


@dataclass
class Clients:
    """AWS clients, passed in so tests can replace them with fakes."""

    agent: Any  # bedrock-agent-runtime client
    table: Any  # DynamoDB Table resource
    sns: Any  # SNS client


def parse_alarm(event: dict) -> dict:
    """Return the CloudWatch alarm dict from an SNS event, or from a plain dict."""
    records = event.get("Records")
    if records:
        return json.loads(records[0]["Sns"]["Message"])
    return event


def build_prompt(alarm: dict) -> str:
    name = alarm.get("AlarmName", "unknown-alarm")
    reason = alarm.get("NewStateReason", "no reason given")
    when = alarm.get("StateChangeTime", "unknown time")
    return (
        f"The CloudWatch alarm '{name}' entered the ALARM state at {when}. "
        f"Alarm reason: {reason}. "
        "Find the matching error in the application logs, explain the most likely root cause, "
        "and recommend a fix. Cite the log lines you used."
    )


def invoke_agent(agent_client: Any, agent_id: str, alias_id: str, session_id: str, prompt: str) -> str:
    """Call the Bedrock agent and join the streamed answer chunks into one string."""
    response = agent_client.invoke_agent(
        agentId=agent_id,
        agentAliasId=alias_id,
        sessionId=session_id,
        inputText=prompt,
    )
    parts = []
    for event in response["completion"]:
        chunk = event.get("chunk")
        if chunk and "bytes" in chunk:
            parts.append(chunk["bytes"].decode("utf-8"))
    return "".join(parts).strip()


def build_summary(alarm_name: str, triaged_at: str, answer: str) -> str:
    return (
        f"Automated triage for alarm: {alarm_name}\n"
        f"Triaged at: {triaged_at}\n\n"
        f"{answer}\n\n"
        "Full record is stored in the triage results table."
    )


def triage(alarm: dict, clients: Clients, env: dict) -> Optional[dict]:
    """Run the triage for one alarm. Returns None if the alarm isn't in the ALARM state."""
    if alarm.get("NewStateValue") != "ALARM":
        return None

    alarm_name = alarm.get("AlarmName", "unknown-alarm")
    prompt = build_prompt(alarm)
    session_id = str(uuid.uuid4())

    answer = invoke_agent(
        clients.agent, env["AGENT_ID"], env["AGENT_ALIAS_ID"], session_id, prompt
    ) or NO_ANSWER
    triaged_at = datetime.now(timezone.utc).isoformat()

    clients.table.put_item(
        Item={
            "alarm_name": alarm_name,
            "triaged_at": triaged_at,
            "session_id": session_id,
            "prompt": prompt,
            "answer": answer,
            "alarm_reason": alarm.get("NewStateReason", ""),
        }
    )

    clients.sns.publish(
        TopicArn=env["NOTIFY_TOPIC_ARN"],
        # SNS subjects must be one line and at most 100 characters.
        Subject=f"Triage: {alarm_name}".replace("\n", " ")[:100],
        Message=build_summary(alarm_name, triaged_at, answer),
    )

    logger.info("Triaged alarm %s (session %s)", alarm_name, session_id)
    return {"status": "triaged", "alarm": alarm_name, "triaged_at": triaged_at}


def _default_clients() -> Clients:
    import boto3  # imported here so the unit tests don't need boto3 installed

    dynamodb = boto3.resource("dynamodb")
    return Clients(
        agent=boto3.client("bedrock-agent-runtime"),
        table=dynamodb.Table(os.environ["TABLE_NAME"]),
        sns=boto3.client("sns"),
    )


def lambda_handler(event, context, clients: Optional[Clients] = None):
    alarm = parse_alarm(event)
    result = triage(alarm, clients or _default_clients(), os.environ)
    if result is None:
        logger.info("Skipping non-ALARM state: %s", alarm.get("NewStateValue"))
        return {"status": "skipped", "reason": "not an ALARM state"}
    return result
