# AI Failure Triage

An AI assistant for on-call engineers. When an application error shows up in CloudWatch Logs, an Amazon Bedrock agent looks up the error code, reads the matching log lines, and proposes a root cause and a fix.

This project began as a fork of the AWS sample [`aws-samples/genai-bedrock-serverless`](https://github.com/aws-samples/genai-bedrock-serverless) (the `cloudops` folder), which is licensed under MIT-0 (see `LICENSE`). The sample shows the core idea: a Bedrock agent with an action group and a knowledge base. This repo extends it toward a production-style, infrastructure-as-code version.

## What it does today

- Uses an **Amazon Bedrock Agent** that breaks a support request into steps, such as looking up the error code, fetching logs, and writing a resolution.
- Uses an **action group**: an AWS Lambda function (`src/cloudopssupport.py`) with an OpenAPI schema (`open-api-spec/cloudopsupport.json`).
- Uses a **knowledge base** backed by Amazon OpenSearch Serverless, filled with product error codes (`data/ProductErrorCodes.xlsx`).
- Reads sample application logs (`data/applogs.csv`) that mimic CloudWatch Logs output.
- Deploys with an AWS SAM template (`template.yaml`).

## Architecture

![Solution architecture](images/solution-arch.png)

![Agent flow](images/flow-arch.png)

## Roadmap

These are the changes planned for this repo, each as its own commit:

- [ ] Replace the SAM template with an **AWS CDK app written in Java**
- [ ] Store each triage result (error, root cause, fix, timestamp) in **DynamoDB**
- [ ] Trigger triage automatically from a **CloudWatch alarm**, sending the summary through **SNS**
- [ ] Add a **GitHub Actions** workflow that runs `cdk synth` and the tests on every push
- [ ] Add unit tests for the Lambda action handlers
- [ ] Add cost and scaling notes (OpenSearch Serverless has a minimum billing floor)

## Prerequisites

- An AWS account with access to a Bedrock foundation model (for example, Anthropic Claude) in your region
- AWS CLI configured
- Python 3.10+ and AWS SAM CLI (for the current version)
- Node.js 20+, Java 17+, and Maven (planned for the CDK version)

## Deploy the current version (SAM)

```bash
cd cloudops
sam build -t template.yaml
sam deploy --resolve-s3 --stack-name ai-failure-triage --capabilities CAPABILITY_NAMED_IAM
```

Then upload the files in `data/` to the buckets shown in the stack outputs (`ProductDocsBucket` and `CloudOpsSupportBucket`), and create a Bedrock knowledge base that points to the product docs bucket.

## Cost warning

OpenSearch Serverless bills for a minimum number of OCUs while the collection exists. Delete the stack when you're done testing:

```bash
sam delete --stack-name ai-failure-triage
```

## Acknowledgements

- Original solution and sample data: AWS samples team, `aws-samples/genai-bedrock-serverless` (MIT-0).

## License

MIT-0. See `LICENSE`.
