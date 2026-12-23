package vn.yourhrm.attendance.internal.domain.capture;

/** Great-circle distance (haversine, mean Earth radius) for geofence checks (BR-ATT-023). */
public final class GeoMath {

    private GeoMath() {
    }

    private static final double EARTH_RADIUS_M = 6_371_008.8;

    public static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_M * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    public static boolean validCoordinate(Double lat, Double lng) {
        return lat != null && lng != null && !lat.isNaN() && !lng.isNaN() && lat >= -90 && lat <= 90 && lng >= -180
                && lng <= 180;
    }
}
