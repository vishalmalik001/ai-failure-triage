import json

import pytest

import triage_orchestrator as orch


ENV = {
    "AGENT_ID": "AGENT123",
    "AGENT_ALIAS_ID": "ALIAS456",
    "TABLE_NAME": "triage-results",
    "NOTIFY_TOPIC_ARN": "arn:aws:sns:us-east-1:123456789012:triage-notify",
}

ALARM = {
    "AlarmName": "app-error-alarm",
    "NewStateValue": "ALARM",
    "NewStateReason": "Threshold Crossed: 1 datapoint [3.0] was >= threshold (1.0)",
    "StateChangeTime": "2026-12-12T13:00:00.000+0000",
}


class FakeAgent:
    def __init__(self, chunks):
        self.chunks = chunks
        self.calls = []

    def invoke_agent(self, **kwargs):
        self.calls.append(kwargs)
        completion = []
        for text in self.chunks:
            completion.append({"chunk": {"bytes": text.encode("utf-8")}})
            completion.append({"trace": {"orchestrationTrace": {}}})  # non-text events are ignored
        return {"completion": completion}


class FakeTable:
    def __init__(self):
        self.items = []

    def put_item(self, Item):
        self.items.append(Item)


class FakeSns:
    def __init__(self):
        self.published = []

    def publish(self, **kwargs):
        self.published.append(kwargs)


def make_clients(chunks=("Root cause: ", "timeout on DynamoDB.")):
    agent = FakeAgent(list(chunks))
    table = FakeTable()
    sns = FakeSns()
    return orch.Clients(agent=agent, table=table, sns=sns), agent, table, sns


@pytest.fixture
def env(monkeypatch):
    for key, value in ENV.items():
        monkeypatch.setenv(key, value)
    return ENV


def test_alarm_in_alarm_state_is_triaged_and_stored(env):
    clients, agent, table, sns = make_clients()

    result = orch.lambda_handler(ALARM, None, clients=clients)

    assert result["status"] == "triaged"
    assert result["alarm"] == "app-error-alarm"

    # The agent was called with the right ids and a prompt that mentions the alarm.
    call = agent.calls[0]
    assert call["agentId"] == "AGENT123"
    assert call["agentAliasId"] == "ALIAS456"
    assert "app-error-alarm" in call["inputText"]

    # The streamed chunks are joined, and non-text events are skipped.
    assert len(table.items) == 1
    item = table.items[0]
    assert item["answer"] == "Root cause: timeout on DynamoDB."
    assert item["alarm_name"] == "app-error-alarm"
    assert item["session_id"] == call["sessionId"]

    # The summary goes to the notification topic, never the alarm topic (avoids a loop).
    assert len(sns.published) == 1
    assert sns.published[0]["TopicArn"] == ENV["NOTIFY_TOPIC_ARN"]
    assert "Root cause: timeout on DynamoDB." in sns.published[0]["Message"]


def test_ok_state_is_skipped_without_calling_anything(env):
    clients, agent, table, sns = make_clients()
    ok_alarm = dict(ALARM, NewStateValue="OK")

    result = orch.lambda_handler(ok_alarm, None, clients=clients)

    assert result["status"] == "skipped"
    assert agent.calls == []
    assert table.items == []
    assert sns.published == []


def test_sns_wrapped_event_is_unwrapped(env):
    clients, _, table, _ = make_clients()
    sns_event = {"Records": [{"Sns": {"Message": json.dumps(ALARM)}}]}

    result = orch.lambda_handler(sns_event, None, clients=clients)

    assert result["status"] == "triaged"
    assert table.items[0]["alarm_name"] == "app-error-alarm"


def test_empty_agent_answer_gets_placeholder(env):
    clients, _, table, _ = make_clients(chunks=["   "])

    orch.lambda_handler(ALARM, None, clients=clients)

    assert table.items[0]["answer"] == orch.NO_ANSWER


def test_prompt_mentions_alarm_name_and_reason():
    prompt = orch.build_prompt(ALARM)

    assert "app-error-alarm" in prompt
    assert "Threshold Crossed" in prompt
    assert "2026-12-12T13:00:00" in prompt


def test_subject_is_single_line_and_under_100_chars(env):
    clients, _, _, sns = make_clients()
    long_alarm = dict(ALARM, AlarmName="x" * 200 + "\nnewline")

    orch.lambda_handler(long_alarm, None, clients=clients)

    subject = sns.published[0]["Subject"]
    assert len(subject) <= 100
    assert "\n" not in subject


def test_missing_env_var_fails_loudly(monkeypatch):
    monkeypatch.delenv("AGENT_ID", raising=False)
    clients, _, _, _ = make_clients()

    with pytest.raises(KeyError):
        orch.lambda_handler(ALARM, None, clients=clients)
