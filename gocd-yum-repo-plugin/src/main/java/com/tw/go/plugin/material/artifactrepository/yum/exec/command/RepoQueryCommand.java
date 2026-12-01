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

import com.thoughtworks.go.plugin.api.logging.Logger;
import com.tw.go.plugin.common.util.ListUtil;
import com.tw.go.plugin.material.artifactrepository.yum.exec.Constants;
import com.tw.go.plugin.material.artifactrepository.yum.exec.YumEnvironmentMap;
import com.tw.go.plugin.material.artifactrepository.yum.exec.message.PackageRevisionMessage;

import java.net.URI;
import java.net.URISyntaxException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static java.lang.Long.parseLong;
import static java.lang.String.format;

public class RepoQueryCommand {
    static final String DELIMITER = "<=>";
    // Only use tags listed by `repoquery --querytags`. Since dnf 4.15, any other tag (e.g. the previously
    // undocumented %{location} and %{relativepath}) is no longer expanded and is output literally.
    static final String QUERY_FORMAT = String.join(DELIMITER,
            "%{name}", "%{version}", "%{release}", "%{arch}", "%{buildtime}", "%{packager}", "%{url}");
    private static final SimpleDateFormat RHEL_8_DATE_FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm");
    private final ProcessRunner processRunner;
    private static final Logger LOGGER = Logger.getLoggerFor(RepoQueryCommand.class);
    private final RepoQueryParams params;

    static {
        RHEL_8_DATE_FMT.setTimeZone(TimeZone.getTimeZone("UTC"));
    }

    public RepoQueryCommand(RepoQueryParams params) {
        this(new ProcessRunner(), params);
    }

    //for tests
    public RepoQueryCommand(ProcessRunner processRunner, RepoQueryParams params) {
        this.processRunner = processRunner;
        this.params = params;
    }

    public PackageRevisionMessage execute() {
        Map<String, String> environment = new YumEnvironmentMap(params.getRepoId()).buildYumEnvironmentMap();

        synchronized (params.getRepoId().intern()) {
            // `--location` cannot be combined with `--qf`, so the package's download location and its other
            // details need separate queries.
            List<String> locations = repoQuery(environment, "--location");
            if (locations.size() > 1) {
                throw multiplePackagesFound(locations);
            }
            List<String> details = repoQuery(environment, "--qf", QUERY_FORMAT);
            return parseOutput(details.get(0), locations.get(0));
        }
    }

    private List<String> repoQuery(Map<String, String> environment, String... outputOptions) {
        List<String> command = new ArrayList<>(List.of(
                "repoquery",
                "--repofrompath=" + params.getRepoFromId(),
                "--repoid=" + params.getRepoId(),
                "-q",
                params.getPackageSpec()));
        command.addAll(List.of(outputOptions));

        ProcessOutput processOutput = processRunner.execute(command.toArray(new String[0]), environment);
        if (isSuccessful(processOutput)) {
            return processOutput.getStdOut();
        }
        String message = format("Error while querying repository with path '%s' and package spec '%s'. %s", params.getRepoUrl(), params.getPackageSpec(), processOutput == null ? "" : processOutput.getStdErrorAsString());
        LOGGER.info(message);
        throw new RuntimeException(message);
    }

    private boolean isSuccessful(ProcessOutput processOutput) {
        return processOutput != null && processOutput.isZeroReturnCode() && processOutput.hasOutput() && !processOutput.hasErrors();
    }

    private MultiplePackageException multiplePackagesFound(List<String> locations) {
        List<String> fileNames = new ArrayList<>();
        for (String location : locations) {
            fileNames.add(location.substring(location.lastIndexOf('/') + 1));
        }
        String message = format("Given Package Spec (%s) resolves to more than one file on the repository: %s", params.getPackageSpec(), ListUtil.join(fileNames));
        LOGGER.info(message);
        return new MultiplePackageException(message);
    }

    private PackageRevisionMessage parseOutput(String details, String location) {
        String[] parts = details.split(DELIMITER);
        String name = parts[0];
        String version = parts[1];
        String release = parts[2];
        String arch = parts[3];
        String buildTime = parts[4];
        String packager = packageTagValue(parts[5]);
        String trackbackUrl = packageTagValue(parts[6]);
        String packageName = format("%s-%s-%s.%s", name, version, release, arch);

        Date timestamp;

        if (buildTime.matches("^\\d+$")) {
            //converting from epoch time
            long timeInMillis = parseLong(buildTime) * 1000;
            timestamp = new Date(timeInMillis);
        } else if (buildTime.matches("^[\\d]{4}-[\\d]{2}-[\\d]{2} [\\d]{1,2}:[\\d]{2}$")) {
            // RHEL 8
            try {
                timestamp = RHEL_8_DATE_FMT.parse(buildTime);
            } catch (ParseException e) {
                throw new IllegalArgumentException(format("Failed to parse buildTime `%s` according to format: %s", buildTime, RHEL_8_DATE_FMT.toPattern()), e);
            }
        } else {
            throw new IllegalArgumentException(format("Don't know how to parse buildTime: %s", buildTime));
        }

        PackageRevisionMessage packageRevision = new PackageRevisionMessage(packageName, timestamp, packager, null, trackbackUrl);
        try {
            packageRevision.addData(Constants.PACKAGE_LOCATION, withoutCredentials(location));
        } catch (RuntimeException e) {
            LOGGER.warn("Could not add data key. Reason : " + e.getMessage());
        }
        return packageRevision;
    }

    /**
     * repoquery includes any credentials from the repository URL in the package location. The location is exposed to
     * jobs as a plain environment variable (shown in job console output), so the credentials must not be included.
     */
    static String withoutCredentials(String location) {
        try {
            String userInfo = new URI(location).getRawUserInfo();
            return userInfo == null ? location : location.replace("//" + userInfo + "@", "//");
        } catch (URISyntaxException e) {
            return location;
        }
    }

    private String packageTagValue(String input) {
        return "NONE".equalsIgnoreCase(input) ? null : input;
    }
}
