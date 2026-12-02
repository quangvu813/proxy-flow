package com.example.network;

import androidx.annotation.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Offline ISO 3166-1 alpha-2 country geographic centroids and map zoom levels.
 * Allows positioning the map at the country of the connected IP or original IP
 * using only free country-level IP APIs (zero paid/quota-limited geolocation APIs).
 */
public final class CountryCoordinates {

    public static final class Coordinates {
        public final double latitude;
        public final double longitude;
        public final double recommendedZoom;

        public Coordinates(double latitude, double longitude, double recommendedZoom) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.recommendedZoom = recommendedZoom;
        }
    }

    private static final double ZOOM_MICRO = 9.0;   // City-states / tiny islands (SG, HK, MC, etc.)
    private static final double ZOOM_SMALL = 6.5;   // Small nations (KR, TW, NL, CH, BE, etc.)
    private static final double ZOOM_MEDIUM = 5.5;  // Medium nations (VN, JP, DE, FR, GB, TH, etc.)
    private static final double ZOOM_LARGE = 4.2;   // Large nations (US, CA, CN, AU, BR, IN, RU, etc.)

    private static final Map<String, Coordinates> BY_CODE = new HashMap<>(260);

    static {
        put("AD", 42.5462, 1.6016, ZOOM_MICRO);
        put("AE", 23.4241, 53.8478, ZOOM_SMALL);
        put("AF", 33.9391, 67.7100, ZOOM_MEDIUM);
        put("AG", 17.0608, -61.7964, ZOOM_MICRO);
        put("AI", 18.2206, -63.0686, ZOOM_MICRO);
        put("AL", 41.1533, 20.1683, ZOOM_SMALL);
        put("AM", 40.0691, 45.0382, ZOOM_SMALL);
        put("AO", -11.2027, 17.8739, ZOOM_MEDIUM);
        put("AQ", -75.2510, -0.0714, ZOOM_LARGE);
        put("AR", -38.4161, -63.6167, ZOOM_LARGE);
        put("AS", -14.2710, -170.1322, ZOOM_MICRO);
        put("AT", 47.5162, 14.5501, ZOOM_SMALL);
        put("AU", -25.2744, 133.7751, ZOOM_LARGE);
        put("AW", 12.5211, -69.9683, ZOOM_MICRO);
        put("AX", 60.1785, 19.9156, ZOOM_MICRO);
        put("AZ", 40.1431, 47.5769, ZOOM_SMALL);
        put("BA", 43.9159, 17.6791, ZOOM_SMALL);
        put("BB", 13.1939, -59.5432, ZOOM_MICRO);
        put("BD", 23.6850, 90.3563, ZOOM_MEDIUM);
        put("BE", 50.5039, 4.4699, ZOOM_SMALL);
        put("BF", 12.2383, -1.5616, ZOOM_MEDIUM);
        put("BG", 42.7339, 25.4858, ZOOM_SMALL);
        put("BH", 25.9304, 50.6378, ZOOM_MICRO);
        put("BI", -3.3731, 29.9189, ZOOM_SMALL);
        put("BJ", 9.3077, 2.3158, ZOOM_MEDIUM);
        put("BL", 17.9000, -62.8333, ZOOM_MICRO);
        put("BM", 32.3214, -64.7574, ZOOM_MICRO);
        put("BN", 4.5353, 114.7277, ZOOM_SMALL);
        put("BO", -16.2902, -63.5887, ZOOM_MEDIUM);
        put("BQ", 12.1784, -68.2385, ZOOM_MICRO);
        put("BR", -14.2350, -51.9253, ZOOM_LARGE);
        put("BS", 25.0343, -77.3963, ZOOM_SMALL);
        put("BT", 27.5142, 90.4336, ZOOM_SMALL);
        put("BV", -54.4208, 3.3464, ZOOM_MICRO);
        put("BW", -22.3285, 24.6849, ZOOM_MEDIUM);
        put("BY", 53.7098, 27.9534, ZOOM_MEDIUM);
        put("BZ", 17.1899, -88.4976, ZOOM_SMALL);
        put("CA", 56.1304, -106.3468, ZOOM_LARGE);
        put("CC", -12.1642, 96.8710, ZOOM_MICRO);
        put("CD", -4.0383, 21.7587, ZOOM_LARGE);
        put("CF", 6.6111, 20.9394, ZOOM_MEDIUM);
        put("CG", -0.2280, 15.8277, ZOOM_MEDIUM);
        put("CH", 46.8182, 8.2275, ZOOM_SMALL);
        put("CI", 7.5400, -5.5471, ZOOM_MEDIUM);
        put("CK", -21.2367, -159.7777, ZOOM_MICRO);
        put("CL", -35.6751, -71.5430, ZOOM_LARGE);
        put("CM", 7.3697, 12.3547, ZOOM_MEDIUM);
        put("CN", 35.8617, 104.1954, ZOOM_LARGE);
        put("CO", 4.5709, -74.2973, ZOOM_MEDIUM);
        put("CR", 9.7489, -83.7534, ZOOM_SMALL);
        put("CU", 21.5218, -77.7812, ZOOM_MEDIUM);
        put("CV", 16.0021, -24.0132, ZOOM_SMALL);
        put("CW", 12.1696, -68.9900, ZOOM_MICRO);
        put("CX", -10.4475, 105.6904, ZOOM_MICRO);
        put("CY", 35.1264, 33.4299, ZOOM_SMALL);
        put("CZ", 49.8175, 15.4730, ZOOM_SMALL);
        put("DE", 51.1657, 10.4515, ZOOM_MEDIUM);
        put("DJ", 11.8251, 42.5903, ZOOM_SMALL);
        put("DK", 56.2639, 9.5018, ZOOM_SMALL);
        put("DM", 15.4150, -61.3710, ZOOM_MICRO);
        put("DO", 18.7357, -70.1627, ZOOM_SMALL);
        put("DZ", 28.0339, 1.6596, ZOOM_LARGE);
        put("EC", -1.8312, -78.1834, ZOOM_MEDIUM);
        put("EE", 58.5953, 25.0136, ZOOM_SMALL);
        put("EG", 26.8206, 30.8025, ZOOM_MEDIUM);
        put("EH", 24.2155, -12.8858, ZOOM_MEDIUM);
        put("ER", 15.1794, 39.7823, ZOOM_MEDIUM);
        put("ES", 40.4637, -3.7492, ZOOM_MEDIUM);
        put("ET", 9.1450, 40.4897, ZOOM_MEDIUM);
        put("FI", 61.9241, 25.7482, ZOOM_MEDIUM);
        put("FJ", -16.5782, 179.4144, ZOOM_SMALL);
        put("FK", -51.7963, -59.5236, ZOOM_SMALL);
        put("FM", 7.4256, 150.5508, ZOOM_SMALL);
        put("FO", 61.8926, -6.9118, ZOOM_SMALL);
        put("FR", 46.2276, 2.2137, ZOOM_MEDIUM);
        put("GA", -0.8037, 11.6094, ZOOM_MEDIUM);
        put("GB", 55.3781, -3.4360, ZOOM_MEDIUM);
        put("GD", 12.2628, -61.6042, ZOOM_MICRO);
        put("GE", 42.3154, 43.3569, ZOOM_SMALL);
        put("GF", 3.9339, -53.1258, ZOOM_SMALL);
        put("GG", 49.4657, -2.5853, ZOOM_MICRO);
        put("GH", 7.9465, -1.0232, ZOOM_MEDIUM);
        put("GI", 36.1377, -5.3454, ZOOM_MICRO);
        put("GL", 71.7069, -42.6043, ZOOM_LARGE);
        put("GM", 13.4432, -15.3101, ZOOM_SMALL);
        put("GN", 9.9456, -9.6966, ZOOM_MEDIUM);
        put("GP", 16.9960, -62.0676, ZOOM_MICRO);
        put("GQ", 1.6508, 10.2679, ZOOM_SMALL);
        put("GR", 39.0742, 21.8243, ZOOM_MEDIUM);
        put("GS", -54.4296, -36.5879, ZOOM_SMALL);
        put("GT", 15.7835, -90.2308, ZOOM_SMALL);
        put("GU", 13.4443, 144.7937, ZOOM_MICRO);
        put("GW", 11.8037, -15.1804, ZOOM_SMALL);
        put("GY", 4.8604, -58.9302, ZOOM_MEDIUM);
        put("HK", 22.3193, 114.1694, ZOOM_MICRO);
        put("HM", -53.0818, 73.5042, ZOOM_MICRO);
        put("HN", 15.2000, -86.2419, ZOOM_SMALL);
        put("HR", 45.1000, 15.2000, ZOOM_SMALL);
        put("HT", 18.9712, -72.2852, ZOOM_SMALL);
        put("HU", 47.1625, 19.5033, ZOOM_SMALL);
        put("ID", -0.7893, 113.9213, ZOOM_LARGE);
        put("IE", 53.4129, -8.2439, ZOOM_SMALL);
        put("IL", 31.0461, 34.8516, ZOOM_SMALL);
        put("IM", 54.2361, -4.5481, ZOOM_MICRO);
        put("IN", 20.5937, 78.9629, ZOOM_LARGE);
        put("IO", -6.3432, 71.8765, ZOOM_MICRO);
        put("IQ", 33.2232, 43.6793, ZOOM_MEDIUM);
        put("IR", 32.4279, 53.6880, ZOOM_MEDIUM);
        put("IS", 64.9631, -19.0208, ZOOM_SMALL);
        put("IT", 41.8719, 12.5674, ZOOM_MEDIUM);
        put("JE", 49.2144, -2.1313, ZOOM_MICRO);
        put("JM", 18.1096, -77.2975, ZOOM_SMALL);
        put("JO", 30.5852, 36.2384, ZOOM_SMALL);
        put("JP", 36.2048, 138.2529, ZOOM_MEDIUM);
        put("KE", -0.0236, 37.9062, ZOOM_MEDIUM);
        put("KG", 41.2044, 74.7661, ZOOM_MEDIUM);
        put("KH", 12.5657, 104.9910, ZOOM_MEDIUM);
        put("KI", -3.3704, -168.7340, ZOOM_SMALL);
        put("KM", -11.8750, 43.8722, ZOOM_MICRO);
        put("KN", 17.3578, -62.7830, ZOOM_MICRO);
        put("KP", 40.3399, 127.5101, ZOOM_MEDIUM);
        put("KR", 35.9078, 127.7669, ZOOM_SMALL);
        put("KW", 29.3117, 47.4818, ZOOM_SMALL);
        put("KY", 19.5135, -80.5670, ZOOM_MICRO);
        put("KZ", 48.0196, 66.9237, ZOOM_LARGE);
        put("LA", 19.8563, 102.4955, ZOOM_MEDIUM);
        put("LB", 33.8547, 35.8623, ZOOM_SMALL);
        put("LC", 13.9094, -60.9789, ZOOM_MICRO);
        put("LI", 47.1660, 9.5554, ZOOM_MICRO);
        put("LK", 7.8731, 80.7718, ZOOM_SMALL);
        put("LR", 6.4281, -9.4295, ZOOM_SMALL);
        put("LS", -29.6100, 28.2336, ZOOM_SMALL);
        put("LT", 55.1694, 23.8813, ZOOM_SMALL);
        put("LU", 49.8153, 6.1296, ZOOM_MICRO);
        put("LV", 56.8796, 24.6032, ZOOM_SMALL);
        put("LY", 26.3351, 17.2283, ZOOM_MEDIUM);
        put("MA", 31.7917, -7.0926, ZOOM_MEDIUM);
        put("MC", 43.7503, 7.4128, ZOOM_MICRO);
        put("MD", 47.4116, 28.3699, ZOOM_SMALL);
        put("ME", 42.7087, 19.3744, ZOOM_SMALL);
        put("MF", 18.0708, -63.0501, ZOOM_MICRO);
        put("MG", -18.7669, 46.8691, ZOOM_MEDIUM);
        put("MH", 7.1315, 171.1845, ZOOM_SMALL);
        put("MK", 41.6086, 21.7453, ZOOM_SMALL);
        put("ML", 17.5707, -3.9962, ZOOM_MEDIUM);
        put("MM", 21.9162, 95.9560, ZOOM_MEDIUM);
        put("MN", 46.8625, 103.8467, ZOOM_LARGE);
        put("MO", 22.1987, 113.5439, ZOOM_MICRO);
        put("MP", 17.3308, 145.3847, ZOOM_MICRO);
        put("MQ", 14.6415, -61.0242, ZOOM_MICRO);
        put("MR", 21.0079, -10.9408, ZOOM_MEDIUM);
        put("MS", 16.7425, -62.1874, ZOOM_MICRO);
        put("MT", 35.9375, 14.3754, ZOOM_MICRO);
        put("MU", -20.3484, 57.5522, ZOOM_MICRO);
        put("MV", 3.2028, 73.2207, ZOOM_SMALL);
        put("MW", -13.2543, 34.3015, ZOOM_MEDIUM);
        put("MX", 23.6345, -102.5528, ZOOM_LARGE);
        put("MY", 4.2105, 101.9758, ZOOM_MEDIUM);
        put("MZ", -18.6657, 35.5296, ZOOM_MEDIUM);
        put("NA", -22.9576, 18.4904, ZOOM_MEDIUM);
        put("NC", -20.9043, 165.6180, ZOOM_SMALL);
        put("NE", 17.6078, 8.0817, ZOOM_MEDIUM);
        put("NF", -29.0408, 167.9547, ZOOM_MICRO);
        put("NG", 9.0820, 8.6753, ZOOM_MEDIUM);
        put("NI", 12.8654, -85.2072, ZOOM_SMALL);
        put("NL", 52.1326, 5.2913, ZOOM_SMALL);
        put("NO", 60.4720, 8.4689, ZOOM_MEDIUM);
        put("NP", 28.3949, 84.1240, ZOOM_SMALL);
        put("NR", -0.5228, 166.9315, ZOOM_MICRO);
        put("NU", -19.0544, -169.8672, ZOOM_MICRO);
        put("NZ", -40.9006, 174.8860, ZOOM_MEDIUM);
        put("OM", 21.5126, 55.9233, ZOOM_MEDIUM);
        put("PA", 8.5380, -80.7821, ZOOM_SMALL);
        put("PE", -9.1900, -75.0152, ZOOM_MEDIUM);
        put("PF", -17.6797, -149.4068, ZOOM_SMALL);
        put("PG", -6.3150, 143.9555, ZOOM_MEDIUM);
        put("PH", 12.8797, 121.7740, ZOOM_MEDIUM);
        put("PK", 30.3753, 69.3451, ZOOM_MEDIUM);
        put("PL", 51.9194, 19.1451, ZOOM_MEDIUM);
        put("PM", 46.9419, -56.2711, ZOOM_MICRO);
        put("PN", -24.7036, -127.4393, ZOOM_MICRO);
        put("PR", 18.2208, -66.5901, ZOOM_SMALL);
        put("PS", 31.9522, 35.2332, ZOOM_MICRO);
        put("PT", 39.3999, -8.2245, ZOOM_SMALL);
        put("PW", 7.5150, 134.5825, ZOOM_MICRO);
        put("PY", -23.4425, -58.4438, ZOOM_MEDIUM);
        put("QA", 25.3548, 51.1839, ZOOM_SMALL);
        put("RE", -21.1151, 55.5364, ZOOM_MICRO);
        put("RO", 45.9432, 24.9668, ZOOM_MEDIUM);
        put("RS", 44.0165, 21.0059, ZOOM_SMALL);
        put("RU", 61.5240, 105.3188, ZOOM_LARGE);
        put("RW", -1.9403, 29.8739, ZOOM_SMALL);
        put("SA", 23.8859, 45.0792, ZOOM_LARGE);
        put("SB", -9.6457, 160.1562, ZOOM_SMALL);
        put("SC", -4.6796, 55.4920, ZOOM_MICRO);
        put("SD", 12.8628, 30.2176, ZOOM_MEDIUM);
        put("SE", 60.1282, 18.6435, ZOOM_MEDIUM);
        put("SG", 1.3521, 103.8198, ZOOM_MICRO);
        put("SH", -24.1435, -10.0307, ZOOM_MICRO);
        put("SI", 46.1512, 14.9955, ZOOM_SMALL);
        put("SJ", 77.5536, 23.6703, ZOOM_SMALL);
        put("SK", 48.6690, 19.6990, ZOOM_SMALL);
        put("SL", 8.4606, -11.7799, ZOOM_SMALL);
        put("SM", 43.9424, 12.4578, ZOOM_MICRO);
        put("SN", 14.4974, -14.4524, ZOOM_MEDIUM);
        put("SO", 5.1521, 46.1996, ZOOM_MEDIUM);
        put("SR", 3.9193, -56.0278, ZOOM_SMALL);
        put("SS", 6.8770, 31.3070, ZOOM_MEDIUM);
        put("ST", 0.1864, 6.6131, ZOOM_MICRO);
        put("SV", 13.7942, -88.8965, ZOOM_SMALL);
        put("SX", 18.0425, -63.0548, ZOOM_MICRO);
        put("SY", 34.8021, 38.9968, ZOOM_MEDIUM);
        put("SZ", -26.5225, 31.4659, ZOOM_SMALL);
        put("TC", 21.6940, -71.7979, ZOOM_MICRO);
        put("TD", 15.4542, 18.7322, ZOOM_MEDIUM);
        put("TF", -49.2804, 69.3486, ZOOM_SMALL);
        put("TG", 8.6195, 0.8248, ZOOM_SMALL);
        put("TH", 15.8700, 100.9925, ZOOM_MEDIUM);
        put("TJ", 38.8610, 71.2761, ZOOM_SMALL);
        put("TK", -8.9674, -171.8559, ZOOM_MICRO);
        put("TL", -8.8742, 125.7275, ZOOM_SMALL);
        put("TM", 38.9697, 59.5563, ZOOM_MEDIUM);
        put("TN", 33.8869, 9.5375, ZOOM_SMALL);
        put("TO", -21.1790, -175.1982, ZOOM_MICRO);
        put("TR", 38.9637, 35.2433, ZOOM_MEDIUM);
        put("TT", 10.6918, -61.2225, ZOOM_MICRO);
        put("TV", -7.1095, 177.6493, ZOOM_MICRO);
        put("TW", 23.6978, 120.9605, ZOOM_SMALL);
        put("TZ", -6.3690, 34.8888, ZOOM_MEDIUM);
        put("UA", 48.3794, 31.1656, ZOOM_MEDIUM);
        put("UG", 1.3733, 32.2903, ZOOM_MEDIUM);
        put("UM", 19.2823, 166.6470, ZOOM_MICRO);
        put("US", 39.8283, -98.5795, ZOOM_LARGE);
        put("UY", -32.5228, -55.7658, ZOOM_SMALL);
        put("UZ", 41.3775, 64.5853, ZOOM_MEDIUM);
        put("VA", 41.9029, 12.4534, ZOOM_MICRO);
        put("VC", 12.9843, -61.2872, ZOOM_MICRO);
        put("VE", 6.4238, -66.5897, ZOOM_MEDIUM);
        put("VG", 18.4207, -64.6400, ZOOM_MICRO);
        put("VI", 18.3358, -64.8963, ZOOM_MICRO);
        put("VN", 14.0583, 108.2772, ZOOM_MEDIUM);
        put("VU", -15.3767, 166.9592, ZOOM_SMALL);
        put("WF", -13.7688, -177.1561, ZOOM_MICRO);
        put("WS", -13.7590, -172.1046, ZOOM_MICRO);
        put("XK", 42.6026, 20.9030, ZOOM_SMALL);
        put("YE", 15.5527, 48.5164, ZOOM_MEDIUM);
        put("YT", -12.8275, 45.1662, ZOOM_MICRO);
        put("ZA", -30.5595, 22.9375, ZOOM_MEDIUM);
        put("ZM", -13.1339, 27.8493, ZOOM_MEDIUM);
        put("ZW", -19.0154, 29.1549, ZOOM_MEDIUM);
    }

    private CountryCoordinates() {}

    private static void put(String code, double lat, double lon, double zoom) {
        BY_CODE.put(code, new Coordinates(lat, lon, zoom));
    }

    @Nullable
    public static Coordinates findByCode(@Nullable String countryCode) {
        if (countryCode == null) return null;
        String norm = countryCode.trim().toUpperCase(Locale.ROOT);
        if (norm.isEmpty()) return null;
        return BY_CODE.get(norm);
    }

    public static double getRecommendedZoom(@Nullable String countryCode, double fallbackZoom) {
        Coordinates c = findByCode(countryCode);
        return c != null ? c.recommendedZoom : fallbackZoom;
    }
}
