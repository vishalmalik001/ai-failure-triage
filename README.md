# AI Failure Triage

**An AI on-call assistant for AWS.** When an application error appears in CloudWatch Logs, an Amazon Bedrock agent looks up the error code, reads the matching logs, and suggests a root cause and a fix.

> Forked from [`aws-samples/genai-bedrock-serverless`](https://github.com/aws-samples/genai-bedrock-serverless) (MIT-0). Extended toward a production-style, infrastructure-as-code version.

---

## How it works

| Step | What happens |
|---|---|
| 1. Ask | An engineer asks: *"What went wrong with HTTP 500 at 10:32?"* |
| 2. Reason | The Bedrock agent breaks the question into steps. |
| 3. Look up | It calls a Lambda action group to fetch the error code and matching log lines. |
| 4. Answer | It returns a root cause, a fix, and the sources it used. |

![Solution architecture](images/solution-arch.png)

![Agent flow](images/flow-arch.png)

## Sample agent output

![Sample prompt and response](images/sample-prompt.png)

![Agent trace](images/agent-trace1.png)

## Tech stack

- **AI:** Amazon Bedrock Agents, Bedrock Knowledge Bases, foundation models such as Anthropic Claude
- **Search:** Amazon OpenSearch Serverless (vector store)
- **Compute:** AWS Lambda (Python)
- **Logs:** Amazon CloudWatch Logs
- **Infrastructure:** AWS SAM today; AWS CDK (Java) planned

## Repo layout

```
cloudops/            (contents at repo root)
├── template.yaml              SAM infrastructure
├── src/cloudopssupport.py     Lambda action group
├── open-api-spec/             API schema the agent calls
├── data/                      error codes and sample app logs
└── images/                    diagrams and screenshots
```

## Quick start

**Prerequisites:** AWS account with Bedrock model access, AWS CLI, AWS SAM CLI, Python 3.10+.

```bash
sam build -t template.yaml
sam deploy --resolve-s3 --stack-name ai-failure-triage --capabilities CAPABILITY_NAMED_IAM
```

1. Upload `data/ProductErrorCodes.xlsx` to the `ProductDocsBucket` output.
2. Upload `data/cloudopsupport.json` and `data/applogs.csv` to `CloudOpsSupportBucket`.
3. Create a Bedrock knowledge base over the product docs bucket, then attach it and the action group to an agent.

> **Cost:** OpenSearch Serverless bills while it exists. Clean up with `sam delete --stack-name ai-failure-triage` when you're done.

## Roadmap

- [ ] Migrate infrastructure to **AWS CDK in Java**
- [ ] Save each triage result to **DynamoDB**
- [ ] Trigger triage from a **CloudWatch alarm** and send results via **SNS**
- [ ] Add **GitHub Actions** to run `cdk synth` and tests on every push
- [ ] Unit tests for the Lambda handlers

## License

MIT-0. See [LICENSE](LICENSE).
