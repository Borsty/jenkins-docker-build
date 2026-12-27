package io.jenkins.plugins.dockerbuild;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CountDownLatch;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.junit.jupiter.JenkinsSessionExtension;

class RestartTest {
    @RegisterExtension
    private final JenkinsSessionExtension sessions = new JenkinsSessionExtension();

    @Test
    void buildsAgainAfterARestart() throws Throwable {
        try (FakeRegistry registry = new FakeRegistry()) {
            registry.addBase("master", "3");
            registry.gate = new CountDownLatch(1);
            sessions.then(j -> {
                DockerBuildStepTest.configure(registry.host());
                WorkflowJob job = j.createProject(WorkflowJob.class, "p");
                String dockerfile = "FROM " + registry.host() + "/master:3\nCOPY target/app.jar /";
                job.setDefinition(new CpsFlowDefinition(
                        DockerBuildStepTest.script(dockerfile, "echo \"ref=${dockerBuild('shop').ref}\""), true));
                j.waitForMessage("COPY target/app.jar", job.scheduleBuild2(0).waitForStart());
            });
            registry.gate.countDown();
            sessions.then(j -> {
                WorkflowRun build =
                        j.jenkins.getItemByFullName("p", WorkflowJob.class).getBuildByNumber(1);
                j.assertBuildStatusSuccess(j.waitForCompletion(build));
                j.assertLogContains("shop@" + LayerFile.digestOf(registry.manifests.get("shop:1")), build);
                assertEquals(
                        1, build.getAction(DockerBuildAction.class).getImages().size());
            });
        }
    }
}
