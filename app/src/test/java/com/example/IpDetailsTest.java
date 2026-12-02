package com.example;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.example.model.IpDetails;
import com.example.network.CountryCoordinates;
import com.example.network.IpLookupService;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * Unit tests for IpDetails comparison, country summary formatting, country centroid resolution,
 * JSON/trace parsing, and HTTP/1.1 chunked decoding using strictly free, keyless endpoints.
 */
@RunWith(RobolectricTestRunner.class)
public class IpDetailsTest {

    @Test
    public void ipComparison_maskedWhenRoutedAndDifferentIpv4() {
        IpDetails origin = new IpDetails("14.161.20.10", "2402:800::1", "", "",
                "Việt Nam", "VN", "", 14.0583, 108.2772, true, false, "");
        IpDetails current = new IpDetails("103.50.12.88", "", "", "",
                "Singapore", "SG", "", 1.3521, 103.8198, true, true, "");

        IpDetails.IpComparisonResult res = new IpDetails.IpComparisonResult(current, origin, 1000L);
        assertTrue(res.isMasked());
        assertEquals("Việt Nam", origin.getLocationSummary());
        assertEquals("Singapore", current.getLocationSummary());
    }

    @Test
    public void ipComparison_notMaskedWhenDirect() {
        IpDetails origin = new IpDetails("14.161.20.10", "", "", "",
                "Việt Nam", "VN", "", 14.0583, 108.2772, true, false, "");
        IpDetails current = origin.copyWithRouted(false);

        IpDetails.IpComparisonResult res = new IpDetails.IpComparisonResult(current, origin, 1000L);
        assertFalse(res.isMasked());
    }

    @Test
    public void parseFirstJsonObject_extractsBodyAroundHttpHeaders() {
        String rawHttp = "HTTP/1.0 200 OK\r\nContent-Type: application/json\r\n\r\n{\"ip\":\"103.1.2.3\"}";
        JSONObject obj = IpLookupService.parseFirstJsonObject(rawHttp);
        assertNotNull(obj);
        assertEquals("103.1.2.3", obj.optString("ip"));
    }

    @Test
    public void decodeHttpResponseBody_decodesChunkedTransferEncoding() {
        String raw = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/json\r\n"
                + "Transfer-Encoding: chunked\r\n\r\n"
                + "11\r\n"
                + "{\"ip\":\"1.2.3.4\"}\n\r\n"
                + "0\r\n\r\n";
        String body = IpLookupService.decodeHttpResponseBody(raw);
        assertEquals("{\"ip\":\"1.2.3.4\"}", body);
    }

    @Test
    public void parseGeoJsCountryJson_extractsIpCountryAndCountryCentroid() throws Exception {
        JSONObject json = new JSONObject("{"
                + "\"country\":\"VN\","
                + "\"country_3\":\"VNM\","
                + "\"ip\":\"113.165.27.192\","
                + "\"name\":\"Vietnam\""
                + "}");

        IpDetails details = IpLookupService.parseGeoJsCountryToDetails(json, true);
        assertEquals("113.165.27.192", details.getIpv4());
        assertEquals("Vietnam", details.getCountry());
        assertEquals("VN", details.getCountryCode());
        assertEquals("", details.getCity());
        assertEquals("", details.getRegion());
        assertEquals("", details.getIsp());
        assertTrue(details.hasCoordinates());
        assertEquals(14.0583, details.getLatitude(), 0.01);
        assertEquals(108.2772, details.getLongitude(), 0.01);
        assertTrue(details.isRoutedViaProxy());
        assertEquals("Vietnam", details.getLocationSummary());

        JSONObject errJson = new JSONObject("{\"error\":\"Invalid IP\"}");
        IpDetails errDetails = IpLookupService.parseGeoJsCountryToDetails(errJson, false);
        assertEquals("", errDetails.getCountry());
        assertEquals("", errDetails.getCountryCode());
        assertFalse(errDetails.hasCoordinates());
    }

    @Test
    public void parseCloudflareTrace_extractsIpCountryAndDistinctCountryCentroid() {
        String trace = "fl=21f42\n"
                + "h=1.1.1.1\n"
                + "ip=8.8.8.8\n"
                + "visit_scheme=https\n"
                + "loc=US\n"
                + "tls=TLSv1.3\n";

        IpDetails details = IpLookupService.parseCloudflareTraceToDetails(trace, false);
        assertEquals("8.8.8.8", details.getIpv4());
        assertEquals("US", details.getCountryCode());
        assertFalse(details.getCountry().isEmpty());
        assertEquals("", details.getCity());
        assertEquals("", details.getRegion());
        assertTrue(details.hasCoordinates());
        assertEquals(39.8283, details.getLatitude(), 0.01);
        assertEquals(-98.5795, details.getLongitude(), 0.01);
    }

    @Test
    public void parseCloudflareTrace_ignoresUnknownLocCodes() {
        String trace = "ip=198.51.100.1\nloc=XX\n";
        IpDetails details = IpLookupService.parseCloudflareTraceToDetails(trace, true);
        assertEquals("198.51.100.1", details.getIpv4());
        assertEquals("", details.getCountryCode());
        assertEquals("", details.getCountry());
        assertFalse(details.hasCoordinates());
    }

    @Test
    public void countryCoordinates_providesDistinctCentroidsAndZooms() {
        CountryCoordinates.Coordinates vn = CountryCoordinates.findByCode("vn");
        CountryCoordinates.Coordinates sg = CountryCoordinates.findByCode("SG");
        CountryCoordinates.Coordinates us = CountryCoordinates.findByCode("US");

        assertNotNull(vn);
        assertNotNull(sg);
        assertNotNull(us);
        assertTrue(Math.abs(vn.latitude - us.latitude) > 20.0);
        assertTrue(sg.recommendedZoom > us.recommendedZoom);
    }

    @Test
    public void isValidIpv4_rejectsIpv6AndInvalidStrings() {
        assertTrue(IpLookupService.isValidIpv4("14.161.20.10"));
        assertFalse(IpLookupService.isValidIpv4("2402:800::1"));
        assertFalse(IpLookupService.isValidIpv4("999.1.2.3"));
        assertFalse(IpLookupService.isValidIpv4(""));
    }
}
