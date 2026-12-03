package com.example.agent;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Only exercises input validation, which returns before any HTTP request is made. */
class CveToolsTest {

    private final CveTools tools = new CveTools();

    @Test
    void cveIdPattern() {
        assertThat(CveTools.CVE_ID.matcher("CVE-2022-22965").matches()).isTrue();
        assertThat(CveTools.CVE_ID.matcher("CVE-2022-1").matches()).isFalse();
        assertThat(CveTools.CVE_ID.matcher("cve-2022-22965").matches()).isFalse();
        assertThat(CveTools.CVE_ID.matcher("CVE-2022-22965; rm -rf /").matches()).isFalse();
    }

    @Test
    void lookupRejectsInvalidIdWithoutCallingOut() {
        assertThat(tools.lookupCve("not-a-cve")).startsWith("Invalid CVE id");
    }

    @Test
    void githubApiRejectsAbsoluteUrls() {
        assertThat(tools.githubApi("https://evil.example/x")).startsWith("Path must be a relative");
    }
}
