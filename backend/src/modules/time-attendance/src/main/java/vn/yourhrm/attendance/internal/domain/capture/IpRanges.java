package vn.yourhrm.attendance.internal.domain.capture;

import java.math.BigInteger;
import java.net.InetAddress;
import java.util.List;

/**
 * IP allow-list of web check-in (BR-ATT-024): CIDR blocks ({@code 203.0.113.0/24}, {@code 2001:db8::/32}) or single
 * addresses. Only literal addresses are parsed (never a DNS lookup).
 */
public final class IpRanges {

    private IpRanges() {
    }

    /** True when {@code ip} lies in one of {@code ranges}; an empty list allows every address. */
    public static boolean allowed(String ip, List<String> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return true;
        }
        byte[] addr = literal(ip);
        if (addr == null) {
            return false;
        }
        for (String r : ranges) {
            if (r != null && contains(r.strip(), addr)) {
                return true;
            }
        }
        return false;
    }

    /** A valid CIDR block or address. */
    public static boolean valid(String range) {
        if (range == null) {
            return false;
        }
        String[] p = range.strip().split("/", 2);
        byte[] base = literal(p[0]);
        if (base == null) {
            return false;
        }
        if (p.length == 1) {
            return true;
        }
        try {
            int bits = Integer.parseInt(p[1]);
            return bits >= 0 && bits <= base.length * 8;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean contains(String range, byte[] addr) {
        if (!valid(range)) {
            return false;
        }
        String[] p = range.split("/", 2);
        byte[] base = literal(p[0]);
        if (base.length != addr.length) {
            return false;
        }
        int bits = p.length == 1 ? base.length * 8 : Integer.parseInt(p[1]);
        if (bits == 0) {
            return true;
        }
        BigInteger mask = BigInteger.ONE.shiftLeft(base.length * 8).subtract(BigInteger.ONE)
                .xor(BigInteger.ONE.shiftLeft(base.length * 8 - bits).subtract(BigInteger.ONE));
        return new BigInteger(1, base).and(mask).equals(new BigInteger(1, addr).and(mask));
    }

    /** The bytes of a literal IPv4 / IPv6 address, else null (host names are refused, no lookup). */
    static byte[] literal(String s) {
        if (s == null) {
            return null;
        }
        String t = s.strip();
        if (t.isEmpty() || !(t.matches("[0-9.]+") || t.contains(":"))) {
            return null;
        }
        if (t.matches("[0-9.]+") && !t.matches("(\\d{1,3}\\.){3}\\d{1,3}")) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(t).getAddress();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
