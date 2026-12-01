/*
 * Copyright 2022 Thoughtworks, Inc.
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

package com.tw.go.plugin.material.artifactrepository.yum.exec.command;

import com.tw.go.plugin.common.util.StringUtil;
import com.tw.go.plugin.material.artifactrepository.yum.exec.Constants;
import com.tw.go.plugin.material.artifactrepository.yum.exec.RepoUrl;
import com.tw.go.plugin.material.artifactrepository.yum.exec.RepoqueryCacheCleaner;
import com.tw.go.plugin.material.artifactrepository.yum.exec.message.PackageRevisionMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.*;

import static com.tw.go.plugin.material.artifactrepository.yum.exec.command.RepoQueryCommand.DELIMITER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class RepoQueryCommandTest {
    @BeforeEach
    public void setUp() throws Exception {
        RepoqueryCacheCleaner.performCleanup();
    }

    @Test
    public void shouldRunRepoqueryCommand() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String repourl = "http://repourl";
        String spec = "pkg-spec";
        String repoFromPath = repoid + "," + repourl;

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath), "http://repourl/location.rpm");
        stubRepoQuery(processRunner, repoid, detailsCommand(repoid, spec, repoFromPath), repoQueryOutput(5, "packager", "http://jenkins.job"));
        PackageRevisionMessage packageRevision = new RepoQueryCommand(processRunner, new RepoQueryParams(repoid, new RepoUrl(repourl, null, null), spec)).execute();

        assertEquals("name-version-release.arch", packageRevision.getRevision());
        assertEquals(new Date(5000), packageRevision.getTimestamp());
        assertEquals("packager", packageRevision.getUser());
        assertEquals("http://repourl/location.rpm", packageRevision.getData().get(Constants.PACKAGE_LOCATION));
        assertEquals("http://jenkins.job", packageRevision.getTrackbackUrl());
        verify(processRunner).execute(locationCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
        verify(processRunner).execute(detailsCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
    }

    @Test
    public void shouldCreatePackageRevisionWithNullParametersWhenRepoQueryReturnsNone() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String repourl = "http://repourl";
        String spec = "pkg-spec";
        String repoFromPath = repoid + "," + repourl;

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath), "http://repourl/location.rpm");
        stubRepoQuery(processRunner, repoid, detailsCommand(repoid, spec, repoFromPath), repoQueryOutput(5, "None", "NOne"));
        PackageRevisionMessage packageRevision = new RepoQueryCommand(processRunner, new RepoQueryParams(repoid, new RepoUrl(repourl, null, null), spec)).execute();

        assertEquals("name-version-release.arch", packageRevision.getRevision());
        assertEquals(new Date(5000), packageRevision.getTimestamp());
        assertNull(packageRevision.getUser());
        assertNull(packageRevision.getTrackbackUrl());
        assertNull(packageRevision.getRevisionComment());
        verify(processRunner).execute(locationCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
        verify(processRunner).execute(detailsCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
    }

    @Test
    public void shouldParseDnfFormattedBuildTimeAsUtc() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String spec = "pkg-spec";
        String repoFromPath = repoid + ",http://repourl";

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath), "http://repourl/location.rpm");
        stubRepoQuery(processRunner, repoid, detailsCommand(repoid, spec, repoFromPath),
                String.join(DELIMITER, "name", "version", "release", "arch", "2013-04-04 05:44", "packager", "http://jenkins.job"));
        PackageRevisionMessage packageRevision = new RepoQueryCommand(processRunner, new RepoQueryParams(repoid, new RepoUrl("http://repourl", null, null), spec)).execute();

        assertEquals(Date.from(java.time.Instant.parse("2013-04-04T05:44:00Z")), packageRevision.getTimestamp());
    }

    @Test
    public void shouldFailOnUnparseableBuildTime() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String spec = "pkg-spec";
        String repoFromPath = repoid + ",http://repourl";

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath), "http://repourl/location.rpm");
        stubRepoQuery(processRunner, repoid, detailsCommand(repoid, spec, repoFromPath),
                String.join(DELIMITER, "name", "version", "release", "arch", "04/04/2013", "packager", "http://jenkins.job"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new RepoQueryCommand(processRunner, new RepoQueryParams(repoid, new RepoUrl("http://repourl", null, null), spec)).execute());
        assertEquals("Don't know how to parse buildTime: 04/04/2013", e.getMessage());
    }

    @Test
    public void shouldThrowExceptionIfCommandFails() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        ArrayList<String> stdErr = new ArrayList<>();
        stdErr.add("err msg");
        when(processRunner.execute(any(), any())).thenReturn(new ProcessOutput(1, null, stdErr));
        try {
            new RepoQueryCommand(processRunner, new RepoQueryParams("repoid", new RepoUrl("http://url", null, null), "spec")).execute();
            fail("expected exception");
        } catch (Exception e) {
            assertEquals("Error while querying repository with path 'http://url' and package spec 'spec'. Error Message: err msg", e.getMessage());
        }
    }

    @Test
    public void shouldThrowExceptionIfDetailsQueryFails() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoFromPath = "repoid,http://url";
        stubRepoQuery(processRunner, "repoid", locationCommand("repoid", "spec", repoFromPath), "http://url/location.rpm");
        when(processRunner.execute(detailsCommand("repoid", "spec", repoFromPath), envMapWithDefaultValues("repoid"))).thenReturn(new ProcessOutput(1, null, new ArrayList<>(List.of("err msg"))));
        try {
            new RepoQueryCommand(processRunner, new RepoQueryParams("repoid", new RepoUrl("http://url", null, null), "spec")).execute();
            fail("expected exception");
        } catch (Exception e) {
            assertEquals("Error while querying repository with path 'http://url' and package spec 'spec'. Error Message: err msg", e.getMessage());
        }
    }

    @Test
    public void shouldRunRepoQueryWithUserCredentialsIfProvided() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String repourl = "http://repohost:1111/some/path";
        String spec = "pkg-spec";
        String repoFromPath = "repoid,http://username:%214321abcd@repohost:1111/some/path";

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath), "http://username:%214321abcd@repohost:1111/some/path/location.rpm");
        stubRepoQuery(processRunner, repoid, detailsCommand(repoid, spec, repoFromPath), repoQueryOutput(5, "packager", "http://jenkins.job"));
        RepoQueryParams params = new RepoQueryParams(repoid, new RepoUrl(repourl, "username", "!4321abcd"), spec);
        PackageRevisionMessage packageRevision = new RepoQueryCommand(processRunner, params).execute();
        assertNotNull(packageRevision);
        verify(processRunner).execute(locationCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
        verify(processRunner).execute(detailsCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
    }

    @Test
    public void shouldNotIncludeCredentialsInTheDownloadLocation() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String repourl = "http://repohost:1111/some/path";
        String spec = "pkg-spec";
        String repoFromPath = "repoid,http://username:%214321abcd@repohost:1111/some/path";

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath), "http://username:%214321abcd@repohost:1111/some/path/getPackage/pkg.rpm");
        stubRepoQuery(processRunner, repoid, detailsCommand(repoid, spec, repoFromPath), repoQueryOutput(5, "packager", "http://jenkins.job"));
        RepoQueryParams params = new RepoQueryParams(repoid, new RepoUrl(repourl, "username", "!4321abcd"), spec);
        PackageRevisionMessage packageRevision = new RepoQueryCommand(processRunner, params).execute();
        assertEquals("http://repohost:1111/some/path/getPackage/pkg.rpm", packageRevision.getData().get(Constants.PACKAGE_LOCATION));
        verify(processRunner).execute(locationCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
        verify(processRunner).execute(detailsCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
    }

    @Test
    public void shouldRemoveOnlyCredentialsFromLocation() {
        assertEquals("https://host/path/a.rpm", RepoQueryCommand.withoutCredentials("https://user:p%40ss@host/path/a.rpm"));
        assertEquals("https://host:8443/path/a.rpm", RepoQueryCommand.withoutCredentials("https://user@host:8443/path/a.rpm"));
        assertEquals("https://host/user:pass@/a.rpm", RepoQueryCommand.withoutCredentials("https://host/user:pass@/a.rpm"));
        assertEquals("file:///repo/a.rpm", RepoQueryCommand.withoutCredentials("file:///repo/a.rpm"));
    }

    @Test
    public void shouldFailCommandExecutionIfMoreThanOneResultIsReturned() {
        ProcessRunner processRunner = mock(ProcessRunner.class);
        String repoid = "repoid";
        String repourl = "http://repohost:1111/some/path";
        String spec = "go-agent";
        String repoFromPath = "repoid,http://username:%214321abcd@repohost:1111/some/path";

        stubRepoQuery(processRunner, repoid, locationCommand(repoid, spec, repoFromPath),
                "http://repohost:1111/some/path/getPackage/go-agent-13.1.0-13422.noarch.rpm",
                "http://repohost:1111/some/path/getPackage/go-agent-13.1.0-13422.x86_64.rpm");
        RepoQueryParams params = new RepoQueryParams(repoid, new RepoUrl(repourl, "username", "!4321abcd"), spec);
        try {
            new RepoQueryCommand(processRunner, params).execute();
            fail("expected failure");
        } catch (MultiplePackageException e) {
            assertEquals("Given Package Spec (go-agent) resolves to more than one file on the repository: go-agent-13.1.0-13422.noarch.rpm, go-agent-13.1.0-13422.x86_64.rpm", e.getMessage());
        }
        verify(processRunner).execute(locationCommand(repoid, spec, repoFromPath), envMapWithDefaultValues(repoid));
        verifyNoMoreInteractions(processRunner);
    }

    @Test
    public void shouldHandleMultipleThreads() throws InterruptedException {
        final StringBuilder errors = new StringBuilder();
        Thread.UncaughtExceptionHandler handler = (t, e) -> errors.append(t.getName()).append(" : ").append(e.getMessage());
        String repoId = UUID.randomUUID().toString();
        ArrayList<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            Thread thread = new Thread(new CommandThread(repoId));
            thread.setUncaughtExceptionHandler(handler);
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }

        if (!StringUtil.isBlank(errors.toString())) {
            fail(errors.toString());
        }
    }

    private void stubRepoQuery(ProcessRunner processRunner, String repoid, String[] command, String... stdOut) {
        when(processRunner.execute(command, envMapWithDefaultValues(repoid))).thenReturn(new ProcessOutput(0, new ArrayList<>(List.of(stdOut)), new ArrayList<>()));
    }

    private String repoQueryOutput(long time, String packager, String trackbackUrl) {
        return "name" + DELIMITER + "version" + DELIMITER + "release" + DELIMITER + "arch" + DELIMITER + time + DELIMITER + packager + DELIMITER + trackbackUrl;
    }

    private String[] locationCommand(String repoid, String spec, String repoFromPath) {
        return new String[]{"repoquery", "--repofrompath=" + repoFromPath, "--repoid=" + repoid, "-q", spec, "--location"};
    }

    private String[] detailsCommand(String repoid, String spec, String repoFromPath) {
        return new String[]{"repoquery", "--repofrompath=" + repoFromPath, "--repoid=" + repoid, "-q", spec, "--qf",
                "%{name}" + DELIMITER + "%{version}" + DELIMITER + "%{release}" + DELIMITER + "%{arch}" + DELIMITER + "%{buildtime}" + DELIMITER + "%{packager}" + DELIMITER + "%{url}"};
    }

    private Map<String, String> envMapWithDefaultValues(String repoid) {
        Map<String, String> expectedEnvMap = new HashMap<>();
        expectedEnvMap.put("HOME", System.getenv("HOME"));
        expectedEnvMap.put("TMPDIR", String.format("/var/tmp/go-yum-plugin-%s", repoid));
        return expectedEnvMap;
    }

    static class CommandThread implements Runnable {
        private final String repoId;
        private final String repoUrl;

        CommandThread(String repoId) {
            this.repoId = repoId;
            repoUrl = "file://" + new File("src/test/repos/samplerepo").getAbsolutePath();
        }

        public void run() {
            new RepoQueryCommand(new RepoQueryParams(repoId, new RepoUrl(repoUrl, null, null), "go-agent")).execute();
        }
    }

    @AfterEach
    public void tearDown() throws Exception {
        RepoqueryCacheCleaner.performCleanup();
    }
}
