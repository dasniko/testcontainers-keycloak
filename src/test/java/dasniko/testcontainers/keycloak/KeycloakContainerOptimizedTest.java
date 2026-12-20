package dasniko.testcontainers.keycloak;

import io.restassured.RestAssured;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.images.builder.ImageFromDockerfile;

import java.nio.file.Paths;

import static dasniko.testcontainers.keycloak.KeycloakContainerTest.KC_IMAGE;
import static io.restassured.RestAssured.given;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;

public class KeycloakContainerOptimizedTest {

    public static final String UPDATING_THE_CONFIGURATION = "Updating the configuration and installing your custom providers, if any. Please wait.";
    private static final String TEMPORARY_KEYCLOAK_IMAGE = "localhost/temporary-testcontainer-keycloak-image:latest";

    private static String imageName;

    private KeycloakContainer keycloakContainer;

    // build the image only once, as concurrent builds with the same tag interfere with each other
    @BeforeAll
    static void buildImage() {
        imageName = new ImageFromDockerfile(TEMPORARY_KEYCLOAK_IMAGE, true)
            .withDockerfile(Paths.get("src/test/resources/Dockerfile"))
            .withTarget("builder")
            .get();
    }

    @BeforeEach
    void setUp() {
        keycloakContainer = new KeycloakContainer(imageName)
            .useTls()
            .withEnv("KC_HOSTNAME_STRICT", "false")
            .withOptimizedFlag();
    }

    @AfterEach
    void tearDown() {
        keycloakContainer.stop();
    }

    @Test
    public void shouldBeAvailableOnHTTPS() {
        keycloakContainer.start();
        RestAssured.useRelaxedHTTPSValidation();
        assertThat(keycloakContainer.getAuthServerUrl(), startsWith("https://"));
        given()
            .when().get(keycloakContainer.getAuthServerUrl())
            .then().statusCode(200);
    }

    @Test
    public void shouldBeAvailableWithProfileProd() {
        keycloakContainer.start();
        assertThat(keycloakContainer.getLogs(), containsString("Profile prod activated."));
    }

    @Test
    public void shouldBeAvailableWithoutInstallingProviderLogMessage() {
        keycloakContainer.start();
        assertThat(keycloakContainer.getLogs(),
            not(containsString(UPDATING_THE_CONFIGURATION)));
    }

    @Test
    public void shouldStartWithProviderInstallationLogMessageWhenOptimizedIsNotSet() {
        try (KeycloakContainer keycloak = new KeycloakContainer(KC_IMAGE)) {
            keycloak.start();
            assertThat(keycloak.getLogs(),
                containsString(UPDATING_THE_CONFIGURATION));
        }
    }
}
