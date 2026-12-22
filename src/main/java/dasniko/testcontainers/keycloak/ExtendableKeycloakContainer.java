/*
 * Copyright (c) 2021 Niko Köbler
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package dasniko.testcontainers.keycloak;

import org.apache.commons.io.FilenameUtils;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.exporter.ZipExporter;
import org.jboss.shrinkwrap.api.importer.ExplodedImporter;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jetbrains.annotations.NotNull;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientsResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.containers.wait.strategy.HttpWaitStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitStrategy;
import org.testcontainers.images.ImagePullPolicy;
import org.testcontainers.images.PullPolicy;
import org.testcontainers.images.RemoteDockerImage;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.requireNonNull;

/**
 * @author Niko Köbler, https://www.n-k.de, @dasniko
 */
@SuppressWarnings({"resource", "unused"})
public abstract class ExtendableKeycloakContainer<SELF extends ExtendableKeycloakContainer<SELF>> extends GenericContainer<SELF> {

    public static final String MASTER_REALM = "master";
    public static final String ADMIN_CLI_CLIENT = "admin-cli";

    private static final String KEYCLOAK_IMAGE = "quay.io/keycloak/keycloak";
    private static final String KEYCLOAK_VERSION = "nightly";

    private static final int KEYCLOAK_PORT_HTTP = 8080;
    private static final int KEYCLOAK_PORT_HTTPS = 8443;
    private static final int KEYCLOAK_PORT_DEBUG = 8787;
    private static final int KEYCLOAK_PORT_MGMT = 9000;

    public static final WaitStrategy LOG_WAIT_STRATEGY = Wait.forLogMessage(".*Listening on\\: http:\\/\\/0\\.0\\.0\\.0:" + KEYCLOAK_PORT_HTTP + "\\. Management interface listening on http\\:\\/\\/0\\.0\\.0\\.0:" + KEYCLOAK_PORT_MGMT +"\\..*", 1);

    private static final Duration DEFAULT_STARTUP_TIMEOUT = Duration.ofMinutes(2);
    private static final int DEFAULT_INITIAL_RAM_PERCENTAGE = 1;
    private static final int DEFAULT_MAX_RAM_PERCENTAGE = 5;

    private static final String KEYCLOAK_START_DEV_COMMAND = "start-dev";
    private static final String KEYCLOAK_START_PRODUCTION_COMMAND = "start";
    private static final String KEYCLOAK_ADMIN_USER = "admin";
    private static final String KEYCLOAK_ADMIN_PASSWORD = "admin";
    private static final String KEYCLOAK_CONTEXT_PATH = "";
    private static final String KEYCLOAK_HOME_DIR = "/opt/keycloak";
    private static final String KEYCLOAK_CONF_DIR = KEYCLOAK_HOME_DIR + "/conf";

    private static final String DEFAULT_KEYCLOAK_PROVIDERS_NAME = "providers.jar";
    private static final String DEFAULT_KEYCLOAK_PROVIDERS_LOCATION = KEYCLOAK_HOME_DIR + "/providers";
    private static final String DEFAULT_REALM_IMPORT_FILES_LOCATION = KEYCLOAK_HOME_DIR + "/data/import/";

    private static final String KEYSTORE_FILE_IN_CONTAINER = KEYCLOAK_CONF_DIR + "/server.keystore";
    private static final String TRUSTSTORE_FILE_IN_CONTAINER = KEYCLOAK_CONF_DIR + "/server.truststore";

    private String startupCommand = KEYCLOAK_START_DEV_COMMAND;
    private String adminUsername = KEYCLOAK_ADMIN_USER;
    private String adminPassword = KEYCLOAK_ADMIN_PASSWORD;
    private String contextPath = KEYCLOAK_CONTEXT_PATH;
    private int initialRamPercentage = DEFAULT_INITIAL_RAM_PERCENTAGE;
    private int maxRamPercentage = DEFAULT_MAX_RAM_PERCENTAGE;

    private final Set<String> importFiles;
    private String tlsCertificateFilename;
    private String tlsCertificateKeyFilename;
    private String tlsKeystoreFilename;
    private String tlsKeystorePassword;
    private String tlsTruststoreFilename;
    private String tlsTruststorePassword;
    private List<String> tlsTrustedCertificateFilenames;
    private boolean useTls = false;
    private boolean disabledCaching = false;
    private boolean metricsEnabled = false;
    private boolean debugEnabled = false;
    private int debugHostPort;
    private boolean debugSuspend = false;
    private HttpsClientAuth httpsClientAuth = HttpsClientAuth.NONE;

    private boolean useVerbose = false;
    private String[] featuresEnabled = null;
    private String[] featuresDisabled = null;

    private Duration startupTimeout = DEFAULT_STARTUP_TIMEOUT;
    private boolean customWaitStrategySet = false;
    private ImagePullPolicy imagePullPolicy = PullPolicy.ageBased(Duration.ofDays(1));

    private List<String> providerClassLocations;
    private List<File> providerLibsLocations;
    private List<String> customCommandParts;

    private boolean bootstrapAdmin = true;
    private boolean optimizeFlag = false;

    private final Map<String, String> openIdConfigCache = new ConcurrentHashMap<>();

    /**
     * Create a KeycloakContainer with the default image and version tag
     *
     * @deprecated use KeycloakContainer(String dockerImageName) or KeycloakContainer(DockerImageName dockerImageName) instead.
     * The behavior of this constructor will change in the future!
     */
    @Deprecated(since = "4.2.0")
    public ExtendableKeycloakContainer() {
        this(KEYCLOAK_IMAGE + ":" + KEYCLOAK_VERSION);
    }

    /**
     * Create a KeycloakContainer by passing the full docker image name
     *
     * @param dockerImageName Full docker image name, e.g. quay.io/keycloak/keycloak:25.0
     */
    public ExtendableKeycloakContainer(String dockerImageName) {
        this(DockerImageName.parse(dockerImageName));
    }

    /**
     * Create a KeycloakContainer by passing the full docker image name
     *
     * @param dockerImageName Full docker image name as DockerImageName object, e.g. DockerImageName.parse("quay.io/keycloak/keycloak:25.0")
     */
    public ExtendableKeycloakContainer(DockerImageName dockerImageName) {
        super(dockerImageName);
        withExposedPorts(KEYCLOAK_PORT_HTTP, KEYCLOAK_PORT_HTTPS, KEYCLOAK_PORT_MGMT);
        importFiles = new HashSet<>();
        withLogConsumer(new Slf4jLogConsumer(logger()));
    }

    @Override
    protected void configure() {
        super.withImagePullPolicy(imagePullPolicy);

        List<String> commandParts = new ArrayList<>();
        if (useVerbose) {
            commandParts.add("--verbose");
        }
        commandParts.add(startupCommand);

        if (!contextPath.equals(KEYCLOAK_CONTEXT_PATH)) {
            withEnv("KC_HTTP_RELATIVE_PATH", contextPath);
        }

        if (featuresEnabled != null) {
            withEnv("KC_FEATURES", String.join(",", featuresEnabled));
        }

        if (featuresDisabled != null) {
            withEnv("KC_FEATURES_DISABLED", String.join(",", featuresDisabled));
        }

        if (bootstrapAdmin) {
            withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", adminUsername);
            withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", adminPassword);
        }

        withEnv("JAVA_OPTS_KC_HEAP", String.format("-XX:InitialRAMPercentage=%d -XX:MaxRAMPercentage=%d", initialRamPercentage, maxRamPercentage));

        if (useTls && isNotBlank(tlsCertificateFilename)) {
            String tlsCertFilePath = KEYCLOAK_CONF_DIR + "/tls.crt";
            String tlsCertKeyFilePath = KEYCLOAK_CONF_DIR + "/tls.key";
            withCopyFileToContainer(MountableFile.forClasspathResource(tlsCertificateFilename), tlsCertFilePath);
            withCopyFileToContainer(MountableFile.forClasspathResource(tlsCertificateKeyFilename), tlsCertKeyFilePath);
            withEnv("KC_HTTPS_CERTIFICATE_FILE", tlsCertFilePath);
            withEnv("KC_HTTPS_CERTIFICATE_KEY_FILE", tlsCertKeyFilePath);
        } else if (useTls && isNotBlank(tlsKeystoreFilename)) {
            withCopyFileToContainer(MountableFile.forClasspathResource(tlsKeystoreFilename), KEYSTORE_FILE_IN_CONTAINER);
            withEnv("KC_HTTPS_KEY_STORE_FILE", KEYSTORE_FILE_IN_CONTAINER);
            withEnv("KC_HTTPS_KEY_STORE_PASSWORD", tlsKeystorePassword);
        }
        if (useTls && isNotBlank(tlsTruststoreFilename)) {
            withCopyFileToContainer(MountableFile.forClasspathResource(tlsTruststoreFilename), TRUSTSTORE_FILE_IN_CONTAINER);
            withEnv("KC_HTTPS_TRUST_STORE_FILE", TRUSTSTORE_FILE_IN_CONTAINER);
            withEnv("KC_HTTPS_TRUST_STORE_PASSWORD", tlsTruststorePassword);
        }
        if (isNotEmpty(tlsTrustedCertificateFilenames)) {
            List<String> truststorePaths = new ArrayList<>();
            tlsTrustedCertificateFilenames.forEach(certificateFilename -> {
                String certPathInContainer = KEYCLOAK_CONF_DIR + (certificateFilename.startsWith("/") ? "" : "/") + certificateFilename;
                withCopyFileToContainer(MountableFile.forClasspathResource(certificateFilename), certPathInContainer);
                truststorePaths.add(certPathInContainer);
            });
            withEnv("KC_TRUSTSTORE_PATHS", String.join(",", truststorePaths));
        }

        if (!this.optimizeFlag) {
            // here are all default build options listed, that would prevent Keycloak from starting, without a new build
            withEnv("KC_HTTPS_CLIENT_AUTH", httpsClientAuth.toString());
            withEnv("KC_HTTPS_MANAGEMENT_CLIENT_AUTH", HttpsClientAuth.NONE.toString());

            withEnv("KC_METRICS_ENABLED", Boolean.toString(metricsEnabled));
        } else {
            commandParts.add("--optimized");
        }

        withEnv("KC_HEALTH_ENABLED", Boolean.toString(Boolean.TRUE));
        if (!customWaitStrategySet) {
            HttpWaitStrategy waitStrategy = Wait.forHttp(contextPath + "/health/ready").forPort(KEYCLOAK_PORT_MGMT);
            if (useTls) {
                waitStrategy = waitStrategy.usingTls().allowInsecure();
            }
            setWaitStrategy(waitStrategy.withStartupTimeout(startupTimeout));
        }

        if (providerClassLocations != null && !providerClassLocations.isEmpty()) {
            AtomicInteger index = new AtomicInteger(0);
            providerClassLocations.forEach(providerClassLocation -> createKeycloakExtensionDeployment(
                DEFAULT_KEYCLOAK_PROVIDERS_LOCATION,
                index.getAndIncrement() + "_" + DEFAULT_KEYCLOAK_PROVIDERS_NAME,
                providerClassLocation
            ));
        }

        if (providerLibsLocations != null) {
            providerLibsLocations.forEach(file -> {
                String containerPath = DEFAULT_KEYCLOAK_PROVIDERS_LOCATION + "/" + file.getName();
                withCopyFileToContainer(MountableFile.forHostPath(file.getAbsolutePath()), containerPath);
            });
        }

        commandParts.add("--import-realm");
        if (!importFiles.isEmpty()) {
            for (String importFile : importFiles) {
                // TODO: a strategy for files with the same name but in the different dirs
                String importFileInContainer = DEFAULT_REALM_IMPORT_FILES_LOCATION + FilenameUtils.getName(importFile);
                withCopyFileToContainer(MountableFile.forClasspathResource(importFile, 0644), importFileInContainer);
            }
        }

        /* caching is disabled per default in dev-mode, thus we overwrite that config, unless #withDisabledCaching() has been called */
        if (!disabledCaching) {
            withEnv("KC_SPI_THEME__CACHE_THEMES", String.valueOf(true));
            withEnv("KC_SPI_THEME__CACHE_TEMPLATES", String.valueOf(true));

            // set the max-age directive for the Cache-Control header to 30 days (Keycloak default)
            withEnv("KC_SPI_THEME__STATIC_MAX_AGE", String.valueOf(2592000));
        }

        if (debugEnabled) {
            withEnv("DEBUG", Boolean.toString(Boolean.TRUE));
            withEnv("DEBUG_PORT", "0.0.0.0:" + KEYCLOAK_PORT_DEBUG);
            if (debugHostPort > 0) {
                addFixedExposedPort(debugHostPort, KEYCLOAK_PORT_DEBUG);
            } else {
                addExposedPort(KEYCLOAK_PORT_DEBUG);
            }
            if (debugSuspend) {
                withEnv("DEBUG_SUSPEND", "y");
            }
        }

        if (customCommandParts != null) {
            logger().warn("You are using custom command parts. " +
                "Container behavior and configuration may be corrupted. " +
                "You are self responsible for proper behavior and functionality!\n" +
                "CustomCommandParts: {}", customCommandParts);
            commandParts.addAll(customCommandParts);
        }

        setCommand(commandParts.toArray(new String[0]));
    }

    @Override
    public SELF withCommand(String cmd) {
        throw new IllegalStateException("You are trying to set custom container commands, which is not supported by this Testcontainer. Try using the withCustomCommand() method.");
    }

    @Override
    public SELF withCommand(String... commandParts) {
        throw new IllegalStateException("You are trying to set custom container commands, which is not supported by this Testcontainer. Try using the withCustomCommand() method.");
    }

    @Override
    public SELF waitingFor(@NotNull WaitStrategy waitStrategy) {
        customWaitStrategySet = true;
        return super.waitingFor(waitStrategy);
    }

    @Deprecated(since = "4.2.0", forRemoval = true)
    public SELF withNightly() {
        this.setDockerImageName(KEYCLOAK_IMAGE + ":nightly");
        return self();
    }

    public SELF withCustomCommand(String cmd) {
        if (customCommandParts == null) {
            customCommandParts = new ArrayList<>();
        }
        customCommandParts.add(cmd);
        return self();
    }

    /**
     * Maps the provided {@code extensionClassFolder} as an exploded providers.jar to the Keycloak providers folder.
     *
     * @param extensionClassFolder a path relative to the current classpath root.
     */
    public void createKeycloakExtensionProvider(String extensionClassFolder) {
        createKeycloakExtensionDeployment(DEFAULT_KEYCLOAK_PROVIDERS_LOCATION, DEFAULT_KEYCLOAK_PROVIDERS_NAME, extensionClassFolder);
    }

    /**
     * Maps the provided {@code extensionClassFolder} as an exploded extension.jar to the {@code deploymentLocation}.
     *
     * @param deploymentLocation   the target deployments location of the Keycloak server.
     * @param extensionName        the name suffix of the created extension.
     * @param extensionClassFolder a path relative to the current classpath root.
     */
    @SuppressWarnings({"ResultOfMethodCallIgnored", "SameParameterValue"})
    protected void createKeycloakExtensionDeployment(String deploymentLocation, String extensionName, String extensionClassFolder) {

        requireNonNull(deploymentLocation, "deploymentLocation must not be null");
        requireNonNull(extensionName, "extensionName must not be null");
        requireNonNull(extensionClassFolder, "extensionClassFolder must not be null");

        String classesLocation = resolveExtensionClassLocation(extensionClassFolder);
        if (new File(classesLocation).exists()) {
            final File file;
            try {
                file = Files.createTempFile("keycloak", ".jar").toFile();
                file.setReadable(true, false);
                file.deleteOnExit();
                ShrinkWrap.create(JavaArchive.class, extensionName)
                    .as(ExplodedImporter.class)
                    .importDirectory(classesLocation)
                    .as(ZipExporter.class)
                    .exportTo(file, true);
                withCopyFileToContainer(MountableFile.forHostPath(file.getAbsolutePath()), deploymentLocation + "/" + extensionName);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

    }

    protected String resolveExtensionClassLocation(String extensionClassFolder) {
        return Paths.get(MountableFile.forClasspathResource(".").getResolvedPath())
            .getParent()
            .getParent()
            .resolve(extensionClassFolder)
            .toString();
    }

    public SELF withProductionMode() {
        this.startupCommand = KEYCLOAK_START_PRODUCTION_COMMAND;
        return self();
    }

    public SELF withRealmImportFile(String importFile) {
        this.importFiles.add(importFile);
        return self();
    }

    public SELF withRealmImportFiles(String... files) {
        Arrays.stream(files).forEach(this::withRealmImportFile);
        return self();
    }

    public SELF withAdminUsername(String adminUsername) {
        this.adminUsername = adminUsername;
        return self();
    }

    public SELF withAdminPassword(String adminPassword) {
        this.adminPassword = adminPassword;
        return self();
    }

    /**
     * Set the context path (<code>KC_HTTP_RELATIVE_PATH</code>) under which Keycloak is served.
     * The path is normalized to have a leading, but no trailing slash. The root path <code>/</code> becomes an empty string.
     *
     * @param contextPath the context path, e.g. <code>/auth</code>
     * @return this container
     */
    public SELF withContextPath(String contextPath) {
        String path = contextPath.replaceAll("/+$", "");
        this.contextPath = path.isEmpty() || path.startsWith("/") ? path : "/" + path;
        return self();
    }

    public SELF withRamPercentage(int initialRamPercentage, int maxRamPercentage) {
        this.initialRamPercentage = initialRamPercentage;
        this.maxRamPercentage = maxRamPercentage;
        return self();
    }

    /**
     * Exposes the given classes locations as an exploded providers.jar.
     *
     * @param classesLocations classes locations relative to the current classpath root.
     */
    public SELF withProviderClassesFrom(String... classesLocations) {
        this.providerClassLocations = Arrays.asList(classesLocations);
        return self();
    }

    /**
     * Exposes the default classes location <code>target/classes</code> as an exploded providers.jar.
     */
    public SELF withDefaultProviderClasses() {
        return withProviderClassesFrom("target/classes");
    }

    public SELF withProviderLibsFrom(List<File> libs) {
        this.providerLibsLocations = libs;
        return self();
    }

    public SELF withStartupTimeout(Duration startupTimeout) {
        this.startupTimeout = startupTimeout;
        return self();
    }

    public SELF useTls() {
        // server.keystore is provided with this testcontainer
        return useTlsKeystore("tls.jks", "changeit");
    }

    public SELF useTls(String tlsCertificateFilename, String tlsCertificateKeyFilename) {
        requireNonNull(tlsCertificateFilename, "tlsCertificateFilename must not be null");
        requireNonNull(tlsCertificateKeyFilename, "tlsCertificateKeyFilename must not be null");
        this.tlsCertificateFilename = tlsCertificateFilename;
        this.tlsCertificateKeyFilename = tlsCertificateKeyFilename;
        this.useTls = true;
        return self();
    }

    public SELF useTlsKeystore(String tlsKeystoreFilename, String tlsKeystorePassword) {
        requireNonNull(tlsKeystoreFilename, "tlsKeystoreFilename must not be null");
        requireNonNull(tlsKeystorePassword, "tlsKeystorePassword must not be null");
        this.tlsKeystoreFilename = tlsKeystoreFilename;
        this.tlsKeystorePassword = tlsKeystorePassword;
        this.useTls = true;
        return self();
    }

    /**
     * Think about using {@link #withTrustedCertificates(List)} and {@link #withHttpsClientAuth(HttpsClientAuth)} instead.
     */
    public SELF useMutualTls(String tlsTruststoreFilename, String tlsTruststorePassword, HttpsClientAuth httpsClientAuth) {
        requireNonNull(tlsTruststoreFilename, "tlsTruststoreFilename must not be null");
        requireNonNull(tlsTruststorePassword, "tlsTruststorePassword must not be null");
        requireNonNull(httpsClientAuth, "httpsClientAuth must not be null");
        this.tlsTruststoreFilename = tlsTruststoreFilename;
        this.tlsTruststorePassword = tlsTruststorePassword;
        this.httpsClientAuth = httpsClientAuth;
        this.useTls = true;
        return self();
    }

    /**
     * Configure the Keycloak Truststore to communicate through TLS.
     *
     * @param tlsTrustedCertificateFilenames List of pkcs12 (p12 or pfx file extensions), PEM files, or directories containing those files
     *                                       that will be used as a system truststore.
     * @return self
     */
    public SELF withTrustedCertificates(List<String> tlsTrustedCertificateFilenames) {
        requireNonNull(tlsTrustedCertificateFilenames, "tlsTrustCertificateFilenames must not be null");
        this.tlsTrustedCertificateFilenames = tlsTrustedCertificateFilenames;
        return self();
    }

    /**
     * Configures the server to require/request client authentication.
     *
     * @param httpsClientAuth The http-client-auth mode
     * @return self
     */
    public SELF withHttpsClientAuth(HttpsClientAuth httpsClientAuth) {
        requireNonNull(httpsClientAuth, "httpsClientAuth must not be null");
        this.httpsClientAuth = httpsClientAuth;
        this.useTls = true;
        return self();
    }

    public SELF withVerboseOutput() {
        this.useVerbose = true;
        return self();
    }

    public SELF withFeaturesEnabled(String... features) {
        this.featuresEnabled = features;
        return self();
    }

    public SELF withFeaturesDisabled(String... features) {
        this.featuresDisabled = features;
        return self();
    }

    public SELF withDisabledCaching() {
        this.disabledCaching = true;
        return self();
    }

    public SELF withEnabledMetrics() {
        this.metricsEnabled = true;
        return self();
    }

    /**
     * Enable remote debugging in Keycloak and expose it on a random port.
     */
    public SELF withDebug() {
        return withDebugFixedPort(0, false);
    }

    /**
     * Enable remote debugging in Keycloak and expose it on a fixed port.
     *
     * @param hostPort The port on the host machine
     * @param suspend Control if Keycloak should wait until a debugger is attached
     */
    public SELF withDebugFixedPort(int hostPort, boolean suspend) {
        return withDebug(hostPort, suspend);
    }

    private SELF withDebug(int hostPort, boolean suspend) {
        this.debugEnabled = true;
        this.debugHostPort = hostPort;
        this.debugSuspend = suspend;
        return self();
    }

    /** Disable default bootstrapping of the keycloak admin. Useful when realms are imported. */
    public SELF withBootstrapAdminDisabled() {
        this.bootstrapAdmin = false;
        return self();
    }

    /**
     * Will add the "--optimized" flag to Keycloak startup command.
     * It will ignore all build time options, that have been set.
     * For example: KC_HTTPS_CLIENT_AUTH, KC_HTTPS_MANAGEMENT_CLIENT_AUTH
     *
     */
    public SELF withOptimizedFlag() {
        this.optimizeFlag = true;
        return self().withProductionMode();
    }

    @Override
    public SELF withImagePullPolicy(ImagePullPolicy imagePullPolicy) {
        this.imagePullPolicy = imagePullPolicy;
        return self();
    }

    /**
     * Returns the keycloak admin. Note that this may not return a functioning admin client
     * if the master realm including users were imported.
     */
    public Keycloak getKeycloakAdminClient() {
        if (useTls) {
            return Keycloak.getInstance(getAuthServerUrl(), MASTER_REALM, getAdminUsername(), getAdminPassword(), ADMIN_CLI_CLIENT, buildSslContext());
        } else {
            return Keycloak.getInstance(getAuthServerUrl(), MASTER_REALM, getAdminUsername(), getAdminPassword(), ADMIN_CLI_CLIENT);
        }
    }

    public void disableLightweightAccessTokenForAdminCliClient(String realm) {
        ClientsResource clients = getKeycloakAdminClient().realm(realm).clients();
        ClientRepresentation client = clients.findByClientId(KeycloakContainer.ADMIN_CLI_CLIENT).get(0);
        Map<String, String> attributes = client.getAttributes();
        attributes.put("client.use.lightweight.access.token.enabled", "false");
        client.setAttributes(attributes);
        clients.get(client.getId()).update(client);
    }

    private SSLContext buildSslContext() {
        SSLContext sslContext;
        try {
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            if (this.tlsKeystoreFilename != null) {
                keyStore.load(loadResourceAsStream(this.tlsKeystoreFilename), this.tlsKeystorePassword.toCharArray());
            } else if (this.tlsCertificateFilename != null) {
                keyStore.load(null);
                CertificateFactory certificateFactory = CertificateFactory.getInstance("X.509");
                X509Certificate certificate = (X509Certificate) certificateFactory.generateCertificate(loadResourceAsStream(this.tlsCertificateFilename));
                keyStore.setCertificateEntry(certificate.getSubjectX500Principal().getName(), certificate);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(keyStore);
            sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, tmf.getTrustManagers(), new SecureRandom());
        } catch (GeneralSecurityException | IOException e) {
            sslContext = null;
        }
        return sslContext;
    }

    private InputStream loadResourceAsStream(String filename) {
        return ExtendableKeycloakContainer.class.getClassLoader().getResourceAsStream(filename);
    }

    public String getProtocol() {
        return String.format("http%s", useTls ? "s": "");
    }

    public String getAuthServerUrl() {
        return String.format("%s://%s:%s%s", getProtocol(), getHost(), useTls ? getHttpsPort() : getHttpPort(), getContextPath());
    }
    public String getMgmtServerUrl() {
        return String.format("%s://%s:%s%s", getProtocol(), getHost(), getHttpMgmtPort(), getContextPath());
    }

    public String getAdminUsername() {
        return adminUsername;
    }

    public String getAdminPassword() {
        return adminPassword;
    }

    public int getHttpPort() {
        return getMappedPort(KEYCLOAK_PORT_HTTP);
    }

    public int getHttpsPort() {
        return getMappedPort(KEYCLOAK_PORT_HTTPS);
    }

    public int getHttpMgmtPort() {
        return getMappedPort(KEYCLOAK_PORT_MGMT);
    }

    /**
     * Get the mapped port for remote debugging. Should only be used if debugging has been enabled.
     * @return the mapped port or <code>-1</code> if debugging has not been configured
     * @see #withDebug()
     * @see #withDebugFixedPort(int, boolean)
     */
    public int getDebugPort() {
        return debugEnabled ? getMappedPort(KEYCLOAK_PORT_DEBUG) : -1;
    }

    public String getContextPath() {
        return contextPath;
    }

    public Duration getStartupTimeout() {
        return startupTimeout;
    }

    @Deprecated(since = "4.2.0", forRemoval = true)
    public String getKeycloakDefaultVersion() {
        RemoteDockerImage image = this.getImage();
        return this.getDockerImageName().endsWith(":nightly") ? "999.0.0-SNAPSHOT" : KEYCLOAK_VERSION;
    }

    public String getOpenIdConfigurationUrl(String realmName) {
        return String.format("%s/realms/%s/.well-known/openid-configuration", getAuthServerUrl(), realmName);
    }

    public String getIssuerUrl(String realmName) {
        return getOpenIdConfigValue(realmName, "issuer");
    }

    public String getAuthorizationEndpoint(String realmName) {
        return getOpenIdConfigValue(realmName, "authorization_endpoint");
    }

    public String getTokenEndpoint(String realmName) {
        return getOpenIdConfigValue(realmName, "token_endpoint");
    }

    public String getJwksUri(String realmName) {
        return getOpenIdConfigValue(realmName, "jwks_uri");
    }

    public String getUserInfoEndpoint(String realmName) {
        return getOpenIdConfigValue(realmName, "userinfo_endpoint");
    }

    public String getEndSessionEndpoint(String realmName) {
        return getOpenIdConfigValue(realmName, "end_session_endpoint");
    }

    public String getAccessToken(String realmName, String clientId, String username, String password) {
        return getAccessToken(realmName, clientId, null, username, password);
    }

    public String getAccessToken(String realmName, String clientId, String clientSecret, String username, String password) {
        return getTokenResponse(realmName, clientId, clientSecret, username, password).getAccessToken();
    }

    public String getClientCredentialsToken(String realmName, String clientId, String clientSecret) {
        return getClientCredentialsTokenResponse(realmName, clientId, clientSecret).getAccessToken();
    }

    public TokenResponse getTokenResponse(String realmName, String clientId, String username, String password) {
        return getTokenResponse(realmName, clientId, null, username, password);
    }

    public TokenResponse getTokenResponse(String realmName, String clientId, String clientSecret, String username, String password) {
        try {
            SimpleHttp request = withTls(SimpleHttp.doPost(getTokenEndpoint(realmName))
                .param("grant_type", "password")
                .param("client_id", clientId)
                .param("username", username)
                .param("password", password));
            if (isNotBlank(clientSecret)) {
                request.param("client_secret", clientSecret);
            }
            return parseTokenResponse(request.asResponse().getBody());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to obtain access token for realm " + realmName, e);
        }
    }

    public TokenResponse getClientCredentialsTokenResponse(String realmName, String clientId, String clientSecret) {
        try {
            SimpleHttp.Response response = withTls(SimpleHttp.doPost(getTokenEndpoint(realmName))
                .param("grant_type", "client_credentials")
                .param("client_id", clientId)
                .param("client_secret", clientSecret))
                .asResponse();
            return parseTokenResponse(response.getBody());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to obtain client credentials token for realm " + realmName, e);
        }
    }

    private TokenResponse parseTokenResponse(String body) {
        return new TokenResponse(
            parseJsonStringField(body, "access_token").orElseThrow(() -> new IllegalStateException("No access_token in token response")),
            parseJsonStringField(body, "id_token").orElse(null),
            parseJsonStringField(body, "refresh_token").orElse(null),
            parseJsonIntField(body, "expires_in").orElse(0),
            parseJsonStringField(body, "token_type").orElse("Bearer")
        );
    }

    private String getOpenIdConfigValue(String realmName, String fieldName) {
        String openIdConfigUrl = getOpenIdConfigurationUrl(realmName);
        String body = openIdConfigCache.computeIfAbsent(realmName, k -> {
            try {
                return withTls(SimpleHttp.doGet(openIdConfigUrl)).asResponse().getBody();
            } catch (IOException e) {
                throw new IllegalStateException("Failed to fetch OpenID configuration from " + openIdConfigUrl, e);
            }
        });
        return parseJsonStringField(body, fieldName)
            .orElseThrow(() -> new IllegalStateException("No '" + fieldName + "' field found in OpenID configuration response from " + openIdConfigUrl));
    }

    private SimpleHttp withTls(SimpleHttp simpleHttp) {
        if (useTls) {
            SSLContext sslContext = buildSslContext();
            if (sslContext != null) {
                simpleHttp.sslContext(sslContext);
            }
        }
        return simpleHttp;
    }

    private Optional<String> parseJsonStringField(String json, String fieldName) {
        Matcher m = Pattern.compile("\"" + fieldName + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }

    private Optional<Integer> parseJsonIntField(String json, String fieldName) {
        Matcher m = Pattern.compile("\"" + fieldName + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Optional.of(Integer.parseInt(m.group(1))) : Optional.empty();
    }

    private boolean isNotBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private boolean isNotEmpty(List<String> l) {
        return l != null && !l.isEmpty();
    }

}
