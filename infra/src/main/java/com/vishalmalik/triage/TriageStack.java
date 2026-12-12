package com.vishalmalik.triage;

import java.util.List;
import java.util.Map;

import software.amazon.awscdk.CfnOutput;
import software.amazon.awscdk.Duration;
import software.amazon.awscdk.RemovalPolicy;
import software.amazon.awscdk.Size;
import software.amazon.awscdk.Stack;
import software.amazon.awscdk.StackProps;
import software.amazon.awscdk.services.cloudwatch.Alarm;
import software.amazon.awscdk.services.cloudwatch.ComparisonOperator;
import software.amazon.awscdk.services.cloudwatch.Metric;
import software.amazon.awscdk.services.cloudwatch.MetricOptions;
import software.amazon.awscdk.services.cloudwatch.TreatMissingData;
import software.amazon.awscdk.services.cloudwatch.actions.SnsAction;
import software.amazon.awscdk.services.dynamodb.Attribute;
import software.amazon.awscdk.services.dynamodb.AttributeType;
import software.amazon.awscdk.services.dynamodb.BillingMode;
import software.amazon.awscdk.services.dynamodb.Table;
import software.amazon.awscdk.services.iam.IPrincipal;
import software.amazon.awscdk.services.iam.ManagedPolicy;
import software.amazon.awscdk.services.iam.PolicyStatement;
import software.amazon.awscdk.services.iam.Role;
import software.amazon.awscdk.services.iam.ServicePrincipal;
import software.amazon.awscdk.services.lambda.Code;
import software.amazon.awscdk.services.lambda.Function;
import software.amazon.awscdk.services.lambda.Runtime;
import software.amazon.awscdk.services.logs.FilterPattern;
import software.amazon.awscdk.services.logs.ILogGroup;
import software.amazon.awscdk.services.logs.LogGroup;
import software.amazon.awscdk.services.logs.MetricFilter;
import software.amazon.awscdk.services.s3.BlockPublicAccess;
import software.amazon.awscdk.services.s3.Bucket;
import software.amazon.awscdk.services.s3.BucketEncryption;
import software.amazon.awscdk.services.s3.BucketProps;
import software.amazon.awscdk.services.s3.CorsRule;
import software.amazon.awscdk.services.s3.HttpMethods;
import software.amazon.awscdk.services.sns.Topic;
import software.amazon.awscdk.services.sns.subscriptions.LambdaSubscription;
import software.constructs.Construct;

/**
 * Java port of the SAM template, plus the automated triage pipeline.
 *
 * Data flow:
 *   CloudWatch Logs --(metric filter)--> alarm --> AlarmTopic --> TriageOrchestrator
 *   TriageOrchestrator --> Bedrock agent (reads logs via CloudOpsSupportLambda)
 *   TriageOrchestrator --> TriageResultsTable (history) and NotifyTopic (summary)
 *
 * Context values (set in cdk.json or with -c):
 *   agentId, agentAliasId  the Bedrock agent created in the console
 *   logGroupName           the application log group to watch for ERROR lines
 */
public class TriageStack extends Stack {

    public TriageStack(final Construct scope, final String id, final StackProps props) {
        super(scope, id, props);

        String account = Stack.of(this).getAccount();
        String region = Stack.of(this).getRegion();
        String agentId = contextString("agentId", "REPLACE_WITH_AGENT_ID");
        String agentAliasId = contextString("agentAliasId", "REPLACE_WITH_ALIAS_ID");
        String logGroupName = contextString("logGroupName", "/app/replace-with-log-group");

        // ---- Logging bucket (access logs for the data bucket) ----
        Bucket loggingBucket = new Bucket(this, "LoggingBucket", BucketProps.builder().build());

        // ---- Data buckets ----
        Bucket cloudOpsSupportBucket = new Bucket(this, "CloudOpsSupportBucket", BucketProps.builder()
                .bucketName("s3-cloudopssupport-" + account + "-" + region)
                .encryption(BucketEncryption.S3_MANAGED)
                .blockPublicAccess(BlockPublicAccess.BLOCK_ALL)
                .enforceSsl(true)
                .cors(List.of(openCors()))
                .serverAccessLogsBucket(loggingBucket)
                .serverAccessLogsPrefix("testing-logs")
                .build());

        Bucket productDocsBucket = new Bucket(this, "ProductDocsBucket", BucketProps.builder()
                .bucketName("s3-productdocs-" + account + "-" + region)
                .encryption(BucketEncryption.S3_MANAGED)
                .blockPublicAccess(BlockPublicAccess.BLOCK_ALL)
                .enforceSsl(true)
                .cors(List.of(openCors()))
                .build());

        // Let S3 write access logs into the logging bucket, only for CloudOpsSupportBucket.
        loggingBucket.addToResourcePolicy(PolicyStatement.Builder.create()
                .actions(List.of("s3:PutObject"))
                .principals(List.<IPrincipal>of(new ServicePrincipal("logging.s3.amazonaws.com")))
                .resources(List.of(loggingBucket.arnForObjects("*")))
                .conditions(Map.<String, Object>of(
                        "ArnLike", Map.of("aws:SourceArn", cloudOpsSupportBucket.getBucketArn()),
                        "StringEquals", Map.of("aws:SourceAccount", account)))
                .build());

        // ---- Triage history and notifications ----
        Table resultsTable = Table.Builder.create(this, "TriageResultsTable")
                .partitionKey(Attribute.builder().name("alarm_name").type(AttributeType.STRING).build())
                .sortKey(Attribute.builder().name("triaged_at").type(AttributeType.STRING).build())
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .removalPolicy(RemovalPolicy.RETAIN)
                .build();

        // Two topics on purpose: if the summary went to the alarm topic, the
        // orchestrator would trigger itself in a loop.
        Topic alarmTopic = Topic.Builder.create(this, "AlarmTopic")
                .displayName("Triage alarm trigger")
                .build();
        Topic notifyTopic = Topic.Builder.create(this, "NotifyTopic")
                .displayName("Triage summaries")
                .build();

        // ---- IAM roles ----
        Role lambdaRole = Role.Builder.create(this, "CloudOpsSupportLambdaExecutionRole")
                .assumedBy(new ServicePrincipal("lambda.amazonaws.com"))
                .managedPolicies(List.of(
                        ManagedPolicy.fromAwsManagedPolicyName("AmazonS3FullAccess"),
                        ManagedPolicy.fromAwsManagedPolicyName("service-role/AWSLambdaBasicExecutionRole"),
                        ManagedPolicy.fromAwsManagedPolicyName("AmazonBedrockFullAccess")))
                .build();

        // Role the Bedrock agent assumes. Kept as in the SAM template; the agent itself is
        // created in the console (see README) and attached to this role.
        Role bedrockAgentRole = Role.Builder.create(this, "AmazonBedrockExecutionRoleForAgents")
                .roleName("AmazonBedrockExecutionRoleForAgents_CloudOps")
                .assumedBy(new ServicePrincipal("bedrock.amazonaws.com"))
                .managedPolicies(List.of(
                        ManagedPolicy.fromAwsManagedPolicyName("AmazonS3FullAccess"),
                        ManagedPolicy.fromAwsManagedPolicyName("AWSLambda_FullAccess"),
                        ManagedPolicy.fromAwsManagedPolicyName("AmazonBedrockFullAccess")))
                .build();

        // Least-privilege role for the orchestrator: only what it actually calls.
        Role orchestratorRole = Role.Builder.create(this, "TriageOrchestratorRole")
                .assumedBy(new ServicePrincipal("lambda.amazonaws.com"))
                .managedPolicies(List.of(
                        ManagedPolicy.fromAwsManagedPolicyName("service-role/AWSLambdaBasicExecutionRole")))
                .build();
        orchestratorRole.addToPrincipalPolicy(PolicyStatement.Builder.create()
                .actions(List.of("bedrock:InvokeAgent"))
                .resources(List.of("arn:aws:bedrock:" + region + ":" + account
                        + ":agent-alias/" + agentId + "/" + agentAliasId))
                .build());

        // ---- Lambda action group (the agent calls this for log lookups) ----
        // Code lives at repo root under src/. CDK runs from infra/, hence "../src".
        // Runtime moved from python3.9 (end of life) to python3.12.
        Function cloudOpsSupportLambda = Function.Builder.create(this, "CloudOpsSupportLambda")
                .runtime(Runtime.PYTHON_3_12)
                .handler("cloudopssupport.lambda_handler")
                .code(Code.fromAsset("../src"))
                .role(lambdaRole)
                .timeout(Duration.seconds(720))
                .memorySize(1280)
                .reservedConcurrentExecutions(100)
                .ephemeralStorageSize(Size.mebibytes(5120))
                .environment(Map.of(
                        "BUCKET_NAME", cloudOpsSupportBucket.getBucketName()))
                .build();

        // Allow Bedrock agents in this account to invoke the Lambda.
        cloudOpsSupportLambda.addPermission("BedrockInvokePermission",
                software.amazon.awscdk.services.lambda.Permission.builder()
                        .principal(new ServicePrincipal("bedrock.amazonaws.com"))
                        .action("lambda:InvokeFunction")
                        .sourceAccount(account)
                        .sourceArn("arn:aws:bedrock:" + region + ":" + account + ":agent/*")
                        .build());

        // ---- Automated triage orchestrator ----
        Function orchestrator = Function.Builder.create(this, "TriageOrchestrator")
                .runtime(Runtime.PYTHON_3_12)
                .handler("triage_orchestrator.lambda_handler")
                .code(Code.fromAsset("../src"))
                .role(orchestratorRole)
                .timeout(Duration.seconds(300))
                .memorySize(512)
                .environment(Map.of(
                        "AGENT_ID", agentId,
                        "AGENT_ALIAS_ID", agentAliasId,
                        "TABLE_NAME", resultsTable.getTableName(),
                        "NOTIFY_TOPIC_ARN", notifyTopic.getTopicArn()))
                .build();

        resultsTable.grantWriteData(orchestratorRole);
        notifyTopic.grantPublish(orchestratorRole);
        alarmTopic.addSubscription(new LambdaSubscription(orchestrator));

        // ---- Alarm: an ERROR line in the app's logs starts a triage ----
        ILogGroup appLogGroup = LogGroup.fromLogGroupName(this, "AppLogGroup", logGroupName);
        MetricFilter errorFilter = MetricFilter.Builder.create(this, "ErrorMetricFilter")
                .logGroup(appLogGroup)
                .metricNamespace("AiFailureTriage")
                .metricName("ErrorCount")
                .filterPattern(FilterPattern.anyTerm("ERROR"))
                .metricValue("1")
                .build();

        Metric errorCount = errorFilter.metric(MetricOptions.builder()
                .statistic("Sum")
                .period(Duration.minutes(5))
                .build());

        Alarm errorAlarm = Alarm.Builder.create(this, "ErrorAlarm")
                .alarmDescription("Application ERROR lines detected; starts automated triage")
                .metric(errorCount)
                .threshold(1)
                .evaluationPeriods(1)
                .comparisonOperator(ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD)
                .treatMissingData(TreatMissingData.NOT_BREACHING)
                .build();
        errorAlarm.addAlarmAction(new SnsAction(alarmTopic));

        // ---- Outputs ----
        CfnOutput.Builder.create(this, "CloudOpsSupportBucketArn")
                .value(cloudOpsSupportBucket.getBucketArn()).build();
        CfnOutput.Builder.create(this, "ProductDocsBucketArn")
                .value(productDocsBucket.getBucketArn()).build();
        CfnOutput.Builder.create(this, "TriageResultsTableName")
                .value(resultsTable.getTableName()).build();
        CfnOutput.Builder.create(this, "NotifyTopicArn")
                .description("Subscribe your email to this topic to receive triage summaries")
                .value(notifyTopic.getTopicArn()).build();
        CfnOutput.Builder.create(this, "Region")
                .description("Deployed Region")
                .value(region).build();
    }

    private String contextString(final String key, final String fallback) {
        Object value = getNode().tryGetContext(key);
        return value == null ? fallback : value.toString();
    }

    private static CorsRule openCors() {
        return CorsRule.builder()
                .allowedHeaders(List.of("*"))
                .allowedMethods(List.of(
                        HttpMethods.GET, HttpMethods.PUT, HttpMethods.HEAD,
                        HttpMethods.POST, HttpMethods.DELETE))
                .allowedOrigins(List.of("*"))
                .build();
    }
}
