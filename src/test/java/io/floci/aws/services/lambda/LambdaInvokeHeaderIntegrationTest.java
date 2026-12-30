package io.floci.aws.services.lambda;

import io.floci.aws.testing.AwsTestClients;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.LambdaException;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@QuarkusTest
class LambdaInvokeHeaderIntegrationTest {

    private static final String MISSING = "header-check-missing-function";
    private static final String INVOKE = "/2015-03-31/functions/" + MISSING + "/invocations";
    private static final String STREAM = "/2021-11-15/functions/" + MISSING + "/response-streaming-invocations";
    private static final String INVOCATION_VALUES = "[DryRun, RequestResponse, Event]";
    private static final String LOG_VALUES = "[Tail, None]";

    @ParameterizedTest
    @ValueSource(strings = {"Nope", "event", ""})
    void anInvalidInvocationTypeIsRejectedBeforeLookup(String value) {
        given().header("X-Amz-Invocation-Type", value).body("{}")
                .when().post(INVOKE)
                .then().statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("1 validation error detected: "
                        + violation(value, "invocationType", INVOCATION_VALUES)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Nope", "tail", ""})
    void anInvalidLogTypeIsRejectedBeforeLookup(String value) {
        given().header("X-Amz-Log-Type", value).body("{}")
                .when().post(INVOKE)
                .then().statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("1 validation error detected: "
                        + violation(value, "logType", LOG_VALUES)));
    }

    @Test
    void bothInvalidHeadersAreReportedBeforeThePayloadIsParsed() {
        given().header("X-Amz-Invocation-Type", "Nope").header("X-Amz-Log-Type", "Bogus").body("x")
                .when().post(INVOKE)
                .then().statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("2 validation errors detected: "
                        + violation("Bogus", "logType", LOG_VALUES) + "; "
                        + violation("Nope", "invocationType", INVOCATION_VALUES)));
    }

    @Test
    void anInvalidInvocationHeaderIsRejectedBeforeTheSynchronousPayloadLimit() {
        given().header("X-Amz-Invocation-Type", "Nope").body(new byte[6 * 1024 * 1024 + 1])
                .when().post(INVOKE)
                .then().statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("1 validation error detected: "
                        + violation("Nope", "invocationType", INVOCATION_VALUES)));
    }

    @Test
    void anInvalidLogHeaderIsRejectedBeforeTheAsynchronousPayloadLimit() {
        given().header("X-Amz-Invocation-Type", "Event").header("X-Amz-Log-Type", "Bogus")
                .body(new byte[1024 * 1024 + 1])
                .when().post(INVOKE)
                .then().statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("1 validation error detected: "
                        + violation("Bogus", "logType", LOG_VALUES)));
    }

    @Test
    void validEventHeadersStillEnforceTheAsynchronousPayloadLimit() {
        given().header("X-Amz-Invocation-Type", "Event").header("X-Amz-Log-Type", "None")
                .body(new byte[1024 * 1024 + 1])
                .when().post(INVOKE)
                .then().statusCode(413).body("__type", equalTo("RequestTooLargeException"));
    }

    @ParameterizedTest
    @CsvSource({"RequestResponse,None", "RequestResponse,Tail", "Event,None", "Event,Tail", "DryRun,None", "DryRun,Tail"})
    void validHeadersReachTheFunctionLookup(String invocationType, String logType) {
        given().header("X-Amz-Invocation-Type", invocationType).header("X-Amz-Log-Type", logType).body("{}")
                .when().post(INVOKE)
                .then().statusCode(404).body("__type", equalTo("ResourceNotFoundException"));
    }

    @Test
    void omittedHeadersReachTheFunctionLookup() {
        given().body("{}").when().post(INVOKE)
                .then().statusCode(404).body("__type", equalTo("ResourceNotFoundException"));
    }

    @Test
    void streamingValidationStillReportsHeadersTogetherWithQualifierViolations() {
        given().header("X-Amz-Log-Type", "Bogus").header("X-Amz-Invocation-Type", "Nope").body("{}")
                .when().post(STREAM + "?Qualifier=a b")
                .then().statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("3 validation errors detected: "
                        + violation("Bogus", "logType", LOG_VALUES) + "; "
                        + violation("Nope", "invocationType", INVOCATION_VALUES) + "; "
                        + "Value 'a b' at 'qualifier' failed to satisfy constraint: "
                        + "Member must satisfy regular expression pattern: \\$(LATEST(\\.PUBLISHED)?)|[a-zA-Z0-9-_$]+"));
    }

    @Test
    void theStreamingPayloadLimitStillPrecedesHeaderValidation() {
        given().header("X-Amz-Invocation-Type", "Nope").body(new byte[6 * 1024 * 1024 + 1])
                .when().post(STREAM)
                .then().statusCode(413).body("__type", equalTo("RequestEntityTooLargeException"));
    }

    @Test
    void sdkInvokeWithAnUnknownInvocationTypeIsRejected() {
        try (LambdaClient lambda = AwsTestClients.create(LambdaClient.builder(), "000000000000", Region.US_EAST_1)) {
            LambdaException error = assertThrows(LambdaException.class,
                    () -> lambda.invoke(request -> request.functionName(MISSING).invocationType("Nope")
                            .payload(SdkBytes.fromUtf8String("{}"))));
            assertEquals(400, error.statusCode());
            assertEquals("ValidationException", error.awsErrorDetails().errorCode());
        }
    }

    private static String violation(String value, String field, String allowed) {
        return "Value '" + value + "' at '" + field + "' failed to satisfy constraint: "
                + "Member must satisfy enum value set: " + allowed;
    }
}
