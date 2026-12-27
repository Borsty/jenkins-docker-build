package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import hudson.model.Result;
import java.util.List;
import java.util.Map;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.cps.SnippetizerTester;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class DockerBuildStepTest {
    private JenkinsRule j;
    private FakeRegistry registry;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        registry = new FakeRegistry();
        registry.addBase("team/master", "3");
        configure(registry.host());
    }

    static void configure(String host) throws Exception {
        String[] login = FakeRegistry.LOGIN.split(":");
        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new UsernamePasswordCredentialsImpl(CredentialsScope.GLOBAL, "registry", "", login[0], login[1]));
        SystemCredentialsProvider.getInstance().save();
        DockerBuildConfiguration.get().setRegistries(List.of(registry("main", host, "registry")));
    }

    private static DockerRegistry registry(String name, String host, String credentialsId) {
        DockerRegistry registry = new DockerRegistry(host);
        registry.setName(name);
        registry.setCredentialsId(credentialsId);
        return registry;
    }

    @AfterEach
    void tearDown() {
        registry.close();
    }

    static String script(String dockerfile, String step) {
        return "node {\nwriteFile file: 'target/app.jar', text: 'the jar'\nwriteFile file: 'Dockerfile', text: '''"
                + dockerfile + "'''\n" + step + "\n}";
    }

    private WorkflowRun run(Result expected, String dockerfile, String step) throws Exception {
        WorkflowJob job = j.jenkins.getItemByFullName("p", WorkflowJob.class);
        if (job == null) {
            job = j.createProject(WorkflowJob.class, "p");
        }
        job.setDefinition(new CpsFlowDefinition(script(dockerfile, step), true));
        return j.buildAndAssertStatus(expected, job);
    }

    private String from() {
        return "FROM " + registry.host() + "/team/master:3\n";
    }

    @Test
    void usesSeveralRegistries() throws Exception {
        try (FakeRegistry other = new FakeRegistry()) {
            DockerBuildConfiguration.get()
                    .setRegistries(List.of(
                            registry("main", registry.host(), "registry"),
                            registry("other", other.host(), "registry")));
            String step = "echo \"pushed ${dockerBuild(image: 'shop', registry: '%s').name}\"";
            // the base image stays in the first registry, whose login comes from the configuration
            WorkflowRun b = run(Result.SUCCESS, from(), step.formatted("other"));
            j.assertLogContains("pushed " + other.host() + "/shop:1", b);
            assertTrue(other.manifests.containsKey("shop:1"));
            assertTrue(!registry.manifests.containsKey("shop:1"));

            b = run(Result.SUCCESS, from(), step.formatted(other.host()));
            j.assertLogContains("pushed " + other.host() + "/shop:2", b);
            b = run(Result.SUCCESS, from(), "dockerBuild 'shop'");
            j.assertLogContains("Pushed " + registry.host() + "/shop:3", b);
            b = run(Result.FAILURE, from(), step.formatted("typo"));
            j.assertLogContains("ERROR: No registry with the name typo, there is: main, other", b);
        }
    }

    @Test
    void registriesSurviveTheConfigurationPage() throws Exception {
        DockerBuildConfiguration configuration = DockerBuildConfiguration.get();
        configuration.setRegistries(
                List.of(registry("main", "a.example.com", "registry"), registry(null, "docker.io", null)));
        j.configRoundtrip();
        List<DockerRegistry> registries = configuration.getRegistries();
        assertEquals(2, registries.size());
        assertEquals("main", registries.get(0).getName());
        assertEquals("a.example.com", registries.get(0).getHost());
        assertEquals("registry", registries.get(0).getCredentialsId());
        assertEquals("docker.io", registries.get(1).label());
        assertTrue(registries.get(1).isAt("registry-1.docker.io"));

        configuration.setRegistries(List.of());
        j.configRoundtrip();
        assertEquals(List.of(), configuration.getRegistries());
    }

    @Test
    void returnsTheNameWithEveryTag() throws Exception {
        WorkflowRun b = run(
                Result.SUCCESS,
                from(),
                "def i = dockerBuild image: 'team/shop', tags: [env.BUILD_NUMBER, 'latest', '1.0']\n"
                        + "def names = i.names.collect { tag, name -> \"${tag}=${name}\" }.join(' ')\n"
                        + "echo \"names: ${names}\"\n"
                        + "echo \"latest: ${i.names.latest}, number: ${i.names[env.BUILD_NUMBER]}, 1.0: ${i.names['1.0']}\"\n"
                        + "echo \"repository: ${i.repository}, tags: ${i.tags}, unknown: ${i.names.other}\"");
        String repository = registry.host() + "/team/shop";
        j.assertLogContains(
                "names: 1=" + repository + ":1 latest=" + repository + ":latest 1.0=" + repository + ":1.0", b);
        j.assertLogContains(
                "latest: " + repository + ":latest, number: " + repository + ":1, 1.0: " + repository + ":1.0", b);
        j.assertLogContains("repository: " + repository + ", tags: [1, latest, 1.0], unknown: null", b);
    }

    @Test
    void addsTheJarToTheBaseImage() throws Exception {
        WorkflowRun b = run(
                Result.SUCCESS,
                from() + "COPY /target/app.jar .\nENV A=1",
                "def i = dockerBuild image: 'shop', tags: ['1.0', 'latest']\necho \"ref=${i.ref} name=${i.name}\"");
        byte[] manifestBytes = registry.manifests.get("shop:1.0");
        JsonNode manifest = new ObjectMapper().readTree(manifestBytes);
        String digest = LayerFile.digestOf(manifestBytes);
        j.assertLogContains("ref=" + registry.host() + "/shop@" + digest + " name=" + registry.host() + "/shop:1.0", b);
        j.assertLogContains("COPY /target/app.jar . → /app/app.jar (7 B)", b);
        assertEquals(digest, LayerFile.digestOf(registry.manifests.get("shop:latest")));

        assertEquals(3, manifest.path("layers").size());
        byte[] layer =
                registry.blobs.get("shop@" + manifest.at("/layers/2/digest").asText());
        assertEquals("750 1500 ", FakeRegistry.read(layer).get("app/")); // as in the base image
        assertTrue(FakeRegistry.read(layer).get("app/app.jar").endsWith(" 0 the jar"));

        JsonNode config = new ObjectMapper()
                .readTree(registry.blobs.get(
                        "shop@" + manifest.at("/config/digest").asText()));
        assertEquals("[\"PATH=/bin\",\"A=1\"]", config.at("/config/Env").toString());
        assertEquals(
                "[\"java\",\"-jar\",\"app.jar\"]",
                config.at("/config/Entrypoint").toString());
        assertEquals(2, config.at("/rootfs/diff_ids").size());
        assertEquals(3, config.path("history").size());

        assertTrue(registry.uploads.get(0).startsWith("mount "), registry.uploads.toString());
        String page = j.createWebClient().getPage(b, "docker-images").asNormalizedText();
        assertTrue(page.contains("6 days old"), page);
        assertTrue(page.contains("3, 3 of them new in the registry"), page);
    }

    /** The real Docker is in the end-to-end tests; this one takes an image that was pushed before. */
    @Test
    void takesTheDockerOfTheNodeIfNeeded() throws Exception {
        run(Result.SUCCESS, from() + "COPY target/app.jar /a.jar", "dockerBuild image: 'shop', tags: ['old']");
        String digest = LayerFile.digestOf(registry.manifests.get("shop:old"));
        registry.manifests.put("shop:" + digest, registry.manifests.get("shop:old"));
        String docker = """
                #!/bin/sh
                echo "$*" >> "$WORKSPACE/calls"
                case "$1" in
                  login) echo "password $(cat)" >> "$WORKSPACE/calls";;
                  build) echo "a=$a, $(cat "$DOCKER_CONFIG/config.json")" >> "$WORKSPACE/calls";;
                  push) echo "0123456789ab: Pushed"; echo "x: digest: %s size: 9";;
                esac
                """.formatted(digest);
        WorkflowRun b = run(
                Result.SUCCESS,
                from() + "RUN x",
                "writeFile file: 'bin/docker', text: '''" + docker.replace("$", "\\$") + "'''\n"
                        + "sh 'chmod +x bin/docker'\nwithEnv([\"PATH+BIN=${pwd()}/bin\"]) {\n"
                        + "def i = dockerBuild image: 'shop', tags: ['1', 'latest'], buildArgs: [a: 'value']\n"
                        + "echo \"ref=${i.ref} names=${i.names}\" }\necho readFile('calls')");
        String shop = registry.host() + "/shop";
        j.assertLogContains("Building with the Docker of the node, because line 2 has RUN", b);
        j.assertLogContains("ref=" + shop + "@" + digest + " names=[1:" + shop + ":1, latest:" + shop + ":latest]", b);
        j.assertLogContains("login --username AWS --password-stdin " + registry.host(), b);
        j.assertLogContains("password registry-token", b);
        j.assertLogContains("--tag " + shop + ":1 --tag " + shop + ":latest --build-arg a ", b);
        j.assertLogContains("a=value, {\"cliPluginsExtraDirs\"", b);
        BuiltImage image = b.getAction(DockerBuildAction.class).getImages().get(0);
        assertEquals(registry.host() + "/team/master:3", image.getBase());
        assertEquals(3, image.getLayers());
    }

    @Test
    void uploadsOnlyWhatIsNew() throws Exception {
        run(Result.SUCCESS, from() + "COPY target/app.jar /a.jar", "dockerBuild 'shop'");
        registry.uploads.clear();
        WorkflowRun b = run(
                Result.SUCCESS,
                from() + "ENV A=1\nCOPY --chown=7 --chmod=700 target/app.jar /b.jar",
                "dockerBuild 'shop'");
        assertEquals(2, registry.uploads.size(), registry.uploads.toString()); // one layer and the configuration
        j.assertLogContains("shop:2 (", b);
        j.assertLogContains("1 of 3 layers were new", b);
        assertTrue(registry.blobs.values().stream().anyMatch(blob -> isLayer(blob, Map.of("b.jar", "700 7 the jar"))));
    }

    @Test
    void looksIntoTheBaseImage() throws Exception {
        run(Result.SUCCESS, from() + "COPY --chown=7 target/app.jar /gone/x", "dockerBuild 'shop'");
        assertTrue(registry.blobs.values().stream()
                .anyMatch(blob -> isLayer(blob, Map.of("gone/", "755 7 ", "gone/x", mode() + " 7 the jar"))));
        WorkflowRun b = run(Result.SUCCESS, from() + "COPY target/app.jar /app", "dockerBuild 'shop'");
        j.assertLogContains("→ /app/app.jar", b);
        b = run(Result.FAILURE, from() + "COPY target/app.jar /link/", "dockerBuild 'shop'");
        j.assertLogContains("ERROR: COPY cannot go through /link, in the base image it is a link to app.", b);
    }

    /** Depends on the umask. */
    private String mode() {
        return registry.blobs.values().stream()
                .flatMap(blob -> files(blob).entrySet().stream())
                .filter(file -> file.getKey().equals("gone/x"))
                .map(file -> file.getValue().split(" ")[0])
                .findFirst()
                .orElseThrow();
    }

    private static Map<String, String> files(byte[] blob) {
        try {
            return blob[0] == 0x1f ? FakeRegistry.read(blob) : Map.of();
        } catch (java.io.IOException e) {
            return Map.of();
        }
    }

    private static boolean isLayer(byte[] blob, Map<String, String> files) {
        return files.equals(files(blob));
    }

    @Test
    void problemsAreShortMessages() throws Exception {
        WorkflowRun b = run(
                Result.FAILURE,
                from() + "RUN apt-get update",
                "writeFile file: 'bin/docker', text: '#!/bin/sh\\nexit 1'\nsh 'chmod +x bin/docker'\n"
                        + "withEnv([\"PATH+BIN=${pwd()}/bin\"]) { dockerBuild 'shop' }");
        j.assertLogContains("ERROR: Dockerfile line 2: RUN needs Docker, which this node does not have.", b);
        b = run(Result.FAILURE, "FROM " + registry.host() + "/missing:1", "dockerBuild 'shop'");
        j.assertLogContains("ERROR: " + registry.host() + "/missing: ", b);
        j.assertLogNotContains("\tat ", b);
        b = run(Result.FAILURE, from(), "dockerBuild image: 'shop', tags: ['not valid']");
        j.assertLogContains("ERROR: Not a valid tag: not valid", b);
        run(Result.SUCCESS, from(), "dockerBuild image: 'shop', tags: ['1']");
        b = run(Result.FAILURE, from() + "ENV other=1", "dockerBuild image: 'shop', tags: ['1']");
        j.assertLogContains("already exists and is immutable", b);
        assertTrue(!j.getLog(b).contains("registry-token"));
    }

    @Test
    void runsOnAnAgent() throws Exception {
        j.createOnlineSlave(hudson.model.Label.get("other"));
        WorkflowJob job = j.createProject(WorkflowJob.class);
        job.setDefinition(new CpsFlowDefinition(
                script(from() + "COPY target/app.jar /", "dockerBuild 'shop'").replace("node {", "node('other') {"),
                true));
        j.assertLogContains("Pushed", j.buildAndAssertSuccess(job));
    }

    @Test
    void ecrNeedsAccessToAws() throws Exception {
        j.createOnlineSlave(hudson.model.Label.get("other"));
        WorkflowJob job = j.createProject(WorkflowJob.class);
        String step = "withEnv(['AWS_ACCESS_KEY_ID=']) { dockerBuild image: 'shop',"
                + " registry: '123456789012.dkr.ecr.eu-central-1.amazonaws.com' }";
        job.setDefinition(new CpsFlowDefinition(script(from(), step).replace("node {", "node('other') {"), true));
        j.assertLogContains("ERROR: No access to AWS", j.buildAndAssertStatus(Result.FAILURE, job));
    }

    @Test
    void otherToolsGetTheLogin() throws Exception {
        WorkflowRun b = run(
                Result.SUCCESS,
                from(),
                "registryLogin { echo \"${env.REGISTRY_USERNAME} ${env.REGISTRY_PASSWORD.length()}"
                        + " ${env.REGISTRY_PASSWORD} at ${env.REGISTRY_HOST}, Snyk: ${env.SNYK_REGISTRY_USERNAME}"
                        + " ${env.SNYK_REGISTRY_PASSWORD}\" }\necho \"after: ${env.REGISTRY_PASSWORD}\"\n"
                        + "registryLogin(registry: 'public.example.com') {"
                        + " echo \"${env.REGISTRY_HOST}: ${env.REGISTRY_USERNAME}\" }");
        j.assertLogContains("public.example.com: null", b);
        j.assertLogContains("AWS 14 **** at " + registry.host() + ", Snyk: AWS ****", b);
        j.assertLogContains("after: null", b);
        j.assertLogNotContains("registry-token", b);
    }

    @Test
    void snippets() throws Exception {
        DockerBuildStep step = new DockerBuildStep("shop");
        step.setCredentialsId("registry");
        new SnippetizerTester(j).assertRoundTrip(step, "dockerBuild credentialsId: 'registry', image: 'shop'");
    }
}
