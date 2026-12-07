package com.example.agent;

/** Canned model answers shared by the offline tests. */
public final class Fixtures {

    public static final String FIX_INFO = """
            {"repository":"example/lib","fixCommit":"abc123","firstFixedRelease":"2.0.1",
             "affectedReleaseLines":["1.x","2.x"]}""";

    public static final String REPORT = """
            {"cveId":"CVE-2099-0001","repository":"example/lib","fixCommit":"abc123","firstFixedRelease":"2.0.1",
             "backports":[
               {"releaseLine":"2.x","verdict":"ALREADY_FIXED","reasoning":"2.0.1 contains the fix"},
               {"releaseLine":"1.x","verdict":"BACKPORTABLE","reasoning":"same code, patch applies"}]}""";

    private Fixtures() {
    }
}
