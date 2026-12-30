package io.floci.aws.services.apigateway;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertAll;

@QuarkusTest
class ApiGatewayUpdateStageIntegrationTest {
    @Test
    void testUpdateStageDescription() {
        String apiId = given()
                .contentType("application/json")
                .body("{\"name\":\"stage-update\"}")
                .when()
                .post("/restapis")
                .then()
                .statusCode(201)
                .extract()
                .path("id");
        String rootId = given().when().get("/restapis/" + apiId + "/resources")
                .then().statusCode(200).extract().path("item[0].id");
        String deploymentId = given().contentType("application/json")
                .body("{\"description\":\"v1\"}")
                .when()
                .post("/restapis/" + apiId + "/deployments")
                .then()
                .statusCode(201)
                .extract()
                .path("id");
        given().contentType("application/json")
                .body("{\"stageName\":\"dev\",\"deploymentId\":\"" + deploymentId + "\",\"description\":\"before\"}")
                .when()
                .post("/restapis/" + apiId + "/stages")
                .then()
                .statusCode(201);
        String patchBody = "{\"patchOperations\":[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"updated\"}]}";
        given().contentType("application/json").body(patchBody)
                .when()
                .patch("/restapis/" + apiId + "/stages/dev")
                .then()
                .statusCode(200)
                .body("description", equalTo("updated"));
        given().when().get("/restapis/" + apiId + "/stages/dev")
                .then()
                .statusCode(200)
                .body("description", equalTo("updated"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/nope", "/*/*/caching/unknown", "/GET/metrics/enabled", "/metrics/enabled",
            "/canarySettings/stageVariableOverrides/name/extra", "/pets/GET /metrics/enabled",
            "/pets/BOGUS/metrics/enabled", "/pets/get/metrics/enabled"})
    void unknownSettingPathRejectsTheEntirePatch(String path) {
        String apiId = given().contentType("application/json")
                .body("{\"name\":\"stage-invalid-path\"}")
                .post("/restapis").then().statusCode(201).extract().path("id");
        try {
            String stagePath = createDevStage(apiId);
            Response response = given().contentType("application/json")
                    .body("""
                            {"patchOperations":[
                                {"op":"replace","path":"/description","value":"changed"},
                                {"op":"replace","path":"/*/*/metrics/enabled","value":"true"},
                                {"op":"replace","path":"%s","value":"1"}
                            ]}
                            """.formatted(path)).patch(stagePath);
            Response stage = given().get(stagePath);
            assertAll(
                    () -> response.then().statusCode(400).body("__type", equalTo("BadRequestException"))
                            .body("message", allOf(
                                    startsWith("Invalid method setting path: " + path + ". Must be one of: ["),
                                    containsString("/{resourcePath}/{httpMethod}/metrics/enabled"),
                                    containsString("/*/*/metrics/enabled"),
                                    endsWith("/variables/{variable_name}, /tracingEnabled]"))),
                    () -> stage.then().statusCode(200)
                            .body("description", equalTo("before"))
                            .body("methodSettings.'*/*'", nullValue()));
        } finally {
            given().delete("/restapis/" + apiId).then().statusCode(202);
        }
    }

    @Test
    void supportedMethodsAndResourceKeyFormsArePreserved() {
        String apiId = given().contentType("application/json")
                .body("{\"name\":\"stage-method-keys\"}")
                .post("/restapis").then().statusCode(201).extract().path("id");
        try {
            String stagePath = createDevStage(apiId);
            String[] supportedKeys = {"*/*", "pets/GET", "pets/POST", "pets/subresource/PUT",
                    "/pets/subresource/PATCH", "~1pets~1subresource/DELETE", "~1/HEAD", "/OPTIONS", "pets/ANY"};
            for (String key : supportedKeys) {
                given().contentType("application/json").body("""
                        {"patchOperations":[
                            {"op":"replace","path":"/%s/metrics/enabled","value":"true"}
                        ]}
                        """.formatted(key)).patch(stagePath).then().statusCode(200);
            }
            Response stage = given().get(stagePath);
            for (String key : supportedKeys) {
                stage.then().statusCode(200).body("methodSettings.'" + key + "'.metricsEnabled", equalTo(true));
            }
        } finally {
            given().delete("/restapis/" + apiId).then().statusCode(202);
        }
    }

    @Test
    void documentedCanaryPathsDoNotBlockOtherwiseSupportedUpdates() {
        String apiId = given().contentType("application/json")
                .body("{\"name\":\"stage-canary-paths\"}")
                .post("/restapis").then().statusCode(201).extract().path("id");
        try {
            String stagePath = createDevStage(apiId);
            // Canary settings are not implemented here. Keep their prior treatment so the
            // unknown-path check does not prevent otherwise supported operations.
            given().contentType("application/json").body("""
                    {"patchOperations":[
                        {"op":"replace","path":"/canarySettings/percentTraffic","value":"25.0"},
                        {"op":"replace","path":"/canarySettings/stageVariableOverrides/newVar","value":"newVal"},
                        {"op":"replace","path":"/canarySettings/stageVariableOverrides/var2","value":"val4"},
                        {"op":"replace","path":"/description","value":"updated"}
                    ]}
                    """).patch(stagePath).then().statusCode(200)
                    .body("description", equalTo("updated"));
            given().get(stagePath).then().statusCode(200).body("description", equalTo("updated"));
        } finally {
            given().delete("/restapis/" + apiId).then().statusCode(202);
        }
    }

    private static String createDevStage(String apiId) {
        String deploymentId = given().contentType("application/json").body("{}")
                .post("/restapis/" + apiId + "/deployments").then().statusCode(201).extract().path("id");
        given().contentType("application/json")
                .body("{\"stageName\":\"dev\",\"deploymentId\":\"" + deploymentId
                        + "\",\"description\":\"before\"}")
                .post("/restapis/" + apiId + "/stages").then().statusCode(201);
        return "/restapis/" + apiId + "/stages/dev";
    }

}
