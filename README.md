# AI Failure Triage

**An AI on-call assistant for AWS.** When an application starts logging errors, this project automatically investigates them with an Amazon Bedrock agent and saves a root-cause summary, so the on-call engineer starts with an answer instead of a blank log search.

![IaC](https://img.shields.io/badge/IaC-AWS%20CDK%20(Java)-orange) ![Tests](https://img.shields.io/badge/tests-pytest-blue) ![CI](https://github.com/vishalmalik001/ai-failure-triage/actions/workflows/ci.yml/badge.svg)

---

## About

AI Failure Triage turns an alarm into an investigation. When an application logs an `ERROR`, the system asks a Bedrock agent to find the matching log lines and the likely root cause, then sends the summary to the on-call team and stores it in DynamoDB.

**Built with:** Amazon Bedrock Agents · Bedrock Knowledge Bases · AWS Lambda (Python 3.12) · Amazon CloudWatch · SNS · DynamoDB · AWS CDK (Java) · GitHub Actions

**Topics:** `aws` `bedrock` `generative-ai` `aws-cdk` `java` `python` `cloudwatch` `on-call` `serverless` `root-cause-analysis`

## Why it exists

When a production alarm fires at 2 a.m., the first 30 to 60 minutes usually go to finding the right error code, pulling the matching log lines, and guessing at a cause. This project does that first pass automatically.

**Who benefits**

- **On-call engineers** get a root-cause summary and a suggested fix in the notification, before they open a laptop.
- **Support teams** can ask the agent about a specific error code and timestamp in plain English.
- **Teams reviewing incidents** get a searchable history of every triage in DynamoDB.

## How it works

```mermaid
flowchart LR
    A[App writes ERROR lines] --> B[CloudWatch metric filter]
    B --> C[CloudWatch alarm]
    C --> D[AlarmTopic - SNS]
    D --> E[TriageOrchestrator - Lambda]
    E --> F[Bedrock agent]
    F --> G[CloudOpsSupportLambda - log lookup]
    F --> H[(Knowledge base - error codes)]
    E --> I[(TriageResultsTable - DynamoDB)]
    E --> J[NotifyTopic - SNS]
    J --> K[Email or Slack]
```

1. A metric filter counts `ERROR` lines in the application's log group.
2. The alarm fires and sends a message to `AlarmTopic`.
3. The orchestrator asks the Bedrock agent to find the root cause.
4. The agent calls the Lambda action group to fetch matching log lines, and uses the knowledge base of error codes.
5. The answer is saved to DynamoDB and sent to `NotifyTopic`.

Two SNS topics are used on purpose. If the summary went back to the alarm topic, the orchestrator would trigger itself forever.

## Architecture

![Solution architecture](images/solution-arch.png)

![Agent flow](images/flow-arch.png)

## Sample agent output

The agent answers a support question with the root cause, the fix, and the sources it used.

![Sample prompt and response](images/sample-prompt.png)

Open **Show trace** on any response to see how the agent reasoned:

![Agent trace 1](images/agent-trace1.png)

![Agent trace 2](images/agent-trace2.png)

![Agent trace 3](images/agent-trace3.png)

## What is in the repo

| Path | What it is |
|---|---|
| `src/triage_orchestrator.py` | Alarm handler: asks the agent, saves the result, sends the summary |
| `src/cloudopssupport.py` | Agent action group: looks up error codes and log lines |
| `tests/` | Unit tests for the orchestrator (pytest, no AWS account needed) |
| `infra/` | AWS CDK stack in Java: buckets, Lambdas, roles, table, topics, alarm |
| `open-api-spec/` | API schema the agent uses to call the action group |
| `data/` | Sample error codes and application logs |
| `.github/workflows/ci.yml` | CI: runs the tests, then compiles the CDK stack and synthesizes it |

## Run the tests

No AWS account is needed.

```bash
pip install -r src/requirements.txt -r tests/requirements-dev.txt
pytest -q
```

## Build and check the infrastructure

Requires Java 17+, Maven, and Node.js 20+ with the CDK CLI (`npm install -g aws-cdk`).

```bash
cd infra
mvn -q compile
cdk synth
```

`cdk synth` prints the CloudFormation template and creates nothing in AWS.

## Deploy (optional)

Deploying creates real AWS resources and may cost money. See the cost notes below first.

```bash
cd infra
cdk bootstrap
cdk deploy -c agentId=<AGENT_ID> -c agentAliasId=<ALIAS_ID> -c logGroupName=/your/app/logs
```

After deploying, subscribe your email to the `NotifyTopicArn` output to receive summaries.

## Cost notes

- Nothing is created until you run `cdk deploy`.
- The main cost is OpenSearch Serverless for the knowledge base, which bills while it exists.
- Bedrock charges per request. The orchestrator only runs on ALARM transitions, which keeps the cost low.
- Delete the stack with `cdk destroy` when you're done testing. The results table is set to `RETAIN`, so delete it manually if you no longer need its data.

## Roadmap

- [x] Infrastructure as code in **AWS CDK (Java)**
- [x] Save each triage result (error, root cause, timestamp) in **DynamoDB**
- [x] Trigger triage from a **CloudWatch alarm** and send the summary through **SNS**
- [x] **GitHub Actions** CI: unit tests plus CDK compile and synth
- [x] Unit tests for the orchestrator
- [ ] Tighten the IAM roles that still use broad managed policies (for example, `AmazonS3FullAccess`)
- [ ] Add an integration test that runs against a deployed stack

## License

MIT-0. See [LICENSE](LICENSE).
