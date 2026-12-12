package com.vishalmalik.triage;

import java.util.List;
import java.util.Map;

import software.amazon.awscdk.CfnOutput;
import software.amazon.awscdk.Duration;
import software.amazon.awscdk.Size;
import software.amazon.awscdk.Stack;
import software.amazon.awscdk.StackProps;
import software.amazon.awscdk.services.iam.IPrincipal;
import software.amazon.awscdk.services.iam.ManagedPolicy;
import software.amazon.awscdk.services.iam.PolicyStatement;
import software.amazon.awscdk.services.iam.Role;
import software.amazon.awscdk.services.iam.ServicePrincipal;
import software.amazon.awscdk.services.lambda.Code;
import software.amazon.awscdk.services.lambda.Function;
import software.amazon.awscdk.services.lambda.Runtime;
import software.amazon.awscdk.services.s3.BlockPublicAccess;
import software.amazon.awscdk.services.s3.Bucket;
import software.amazon.awscdk.services.s3.BucketEncryption;
import software.amazon.awscdk.services.s3.CorsRule;
import software.amazon.awscdk.services.s3.HttpMethods;
import software.amazon.awscdk.services.s3.BucketProps;
import software.constructs.Construct;

/**
 * Java port of the SAM template in cloudops/template.yaml.
 *
 * Resources (same names as the SAM version):
 *   - CloudOpsSupportLambda       Python Lambda action group for the Bedrock agent
 *   - CloudOpsSupportBucket       S3 bucket with applogs.csv and the OpenAPI spec
 *   - ProductDocsBucket           S3 bucket for the knowledge base documents
 *   - LoggingBucket               S3 server access logs for CloudOpsSupportBucket
 *   - Two IAM roles               one for the Lambda, one for the Bedrock agent
 */
public class TriageStack extends Stack {

    public TriageStack(final Construct scope, final String id, final StackProps props) {
        super(scope, id, props);

        String account = Stack.of(this).getAccount();
        String region = Stack.of(this).getRegion();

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

        // ---- Lambda action group ----
        // Code lives at repo root under src/. CDK runs from infra/, hence "../src".
        // NOTE: Runtime moved from python3.9 (end of life) to python3.12.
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

        // ---- Outputs (same as the SAM Outputs section) ----
        CfnOutput.Builder.create(this, "CloudOpsSupportBucketArn")
                .value(cloudOpsSupportBucket.getBucketArn()).build();
        CfnOutput.Builder.create(this, "ProductDocsBucketArn")
                .value(productDocsBucket.getBucketArn()).build();
        CfnOutput.Builder.create(this, "Region")
                .description("Deployed Region")
                .value(region).build();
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
