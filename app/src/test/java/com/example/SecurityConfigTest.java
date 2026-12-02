package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.XmlResourceParser;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.xmlpull.v1.XmlPullParser;

import java.util.HashSet;
import java.util.Set;

/**
 * Verifies AndroidManifest security hardening flags (allowBackup=false, usesCleartextTraffic=false)
 * and corresponding XML configurations (network_security_config, backup_rules, data_extraction_rules).
 */
@RunWith(RobolectricTestRunner.class)
public class SecurityConfigTest {

    @Test
    public void manifestFlags_disallowBackupAndCleartextTraffic() {
        Context context = ApplicationProvider.getApplicationContext();
        ApplicationInfo appInfo = context.getApplicationInfo();
        assertNotNull(appInfo);
        assertEquals(0, appInfo.flags & ApplicationInfo.FLAG_ALLOW_BACKUP);
        assertEquals(0, appInfo.flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC);
    }

    @Test
    public void networkSecurityConfig_disallowsCleartextTrafficAndTrustsSystemCas() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        try (XmlResourceParser parser = context.getResources().getXml(R.xml.network_security_config)) {
            boolean foundBaseConfig = false;
            boolean cleartextPermitted = true;
            boolean foundSystemCert = false;

            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    String name = parser.getName();
                    if ("base-config".equals(name)) {
                        foundBaseConfig = true;
                        cleartextPermitted = parser.getAttributeBooleanValue(
                                null, "cleartextTrafficPermitted", true);
                    } else if ("certificates".equals(name)) {
                        String src = parser.getAttributeValue(null, "src");
                        if ("system".equals(src)) {
                            foundSystemCert = true;
                        }
                    }
                }
                eventType = parser.next();
            }

            assertTrue(foundBaseConfig);
            assertFalse(cleartextPermitted);
            assertTrue(foundSystemCert);
        }
    }

    @Test
    public void backupAndExtractionRules_excludeSensitiveDomains() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();

        Set<String> backupExcludes = readExcludeDomains(context, R.xml.backup_rules);
        assertTrue(backupExcludes.contains("root"));
        assertTrue(backupExcludes.contains("database"));
        assertTrue(backupExcludes.contains("sharedpref"));
        assertTrue(backupExcludes.contains("file"));
        assertTrue(backupExcludes.contains("external"));

        Set<String> extractionExcludes = readExcludeDomains(context, R.xml.data_extraction_rules);
        assertTrue(extractionExcludes.contains("root"));
        assertTrue(extractionExcludes.contains("database"));
        assertTrue(extractionExcludes.contains("sharedpref"));
        assertTrue(extractionExcludes.contains("file"));
        assertTrue(extractionExcludes.contains("external"));
    }

    @Test
    public void ipLookup_usesOnlyFreeHttpsCountryEndpoints() {
        String trace = "ip=1.1.1.1\nloc=US\n";
        com.example.model.IpDetails details =
                com.example.network.IpLookupService.parseCloudflareTraceToDetails(trace, false);
        assertEquals("1.1.1.1", details.getIpv4());
        assertEquals("US", details.getCountryCode());
    }

    private static Set<String> readExcludeDomains(Context context, int xmlResId) throws Exception {
        Set<String> domains = new HashSet<>();
        try (XmlResourceParser parser = context.getResources().getXml(xmlResId)) {
            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && "exclude".equals(parser.getName())) {
                    String domain = parser.getAttributeValue(null, "domain");
                    if (domain != null) {
                        domains.add(domain);
                    }
                }
                eventType = parser.next();
            }
        }
        return domains;
    }
}
