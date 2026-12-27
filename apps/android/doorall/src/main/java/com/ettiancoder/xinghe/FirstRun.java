package com.ettiancoder.xinghe;

/** Only retire split-package state. The locally imported electronic key is separate. */
final class FirstRun {
    static final String COMPLETE = "unified.initialized.v1";
    static boolean retire(String key) {
        return key.startsWith("renew.") || switch (key) {
            case "optIn", "armedAt", "armedBoot", "pairId" -> true;
            default -> false;
        };
    }
}
