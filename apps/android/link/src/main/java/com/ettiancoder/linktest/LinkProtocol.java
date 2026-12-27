package com.ettiancoder.linktest;

import java.util.regex.Pattern;

final class LinkProtocol {
    private static final Pattern REQUEST = Pattern.compile("PING [a-z0-9]{12,32}");

    private LinkProtocol() {}

    // Only a non-sensitive, fixed-format round-trip test. No command dispatch.
    static String reply(String line) {
        if (line == null || !REQUEST.matcher(line).matches()) return null;
        return "PONG " + line.substring(5) + "\n";
    }
}
