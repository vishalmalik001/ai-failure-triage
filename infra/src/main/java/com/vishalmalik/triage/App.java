package com.vishalmalik.triage;

import software.amazon.awscdk.Environment;
import software.amazon.awscdk.StackProps;

/**
 * CDK entry point. Account and region come from your AWS CLI profile
 * (CDK_DEFAULT_ACCOUNT / CDK_DEFAULT_REGION) unless set explicitly.
 */
public final class App {

    public static void main(final String[] args) {
        // Fully qualified: this class is also named App, so the CDK App import would clash.
        software.amazon.awscdk.App app = new software.amazon.awscdk.App();

        new TriageStack(app, "AiFailureTriageStack", StackProps.builder()
                .env(Environment.builder()
                        .account(System.getenv("CDK_DEFAULT_ACCOUNT"))
                        .region(System.getenv("CDK_DEFAULT_REGION"))
                        .build())
                .description("AI failure triage: Bedrock agent, Lambda action group, S3 data buckets")
                .build());

        app.synth();
    }
}
