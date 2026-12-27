package com.ettiancoder.xinghe;

import java.util.Arrays;
import java.util.LinkedHashSet;

/** Wire values are never inferred from translated UI strings. */
final class BatteryPolicy {
    static final int OFFLINE = -1, DENIED = -2, BLE_ERROR = -3, TIMEOUT = -4, BUSY = -5,
            AUTH = -6, REIMPORT = -7, NO_AD = -8;
    static final long READ_MS = 25_000, SCAN_MS = 9_000, CHECK_MS = 300_000;

    static int measured(int value) {
        return value >= 0 && value <= 100 ? value : BLE_ERROR;
    }

    static boolean canRecover(int previousBoot, int nowBoot, long enabledAt, long stoppedByUser) {
        return previousBoot >= 0 && nowBoot > previousBoot && enabledAt > 0 && enabledAt > stoppedByUser;
    }

    static boolean matches(String mac, String device, long startNs, long sampleNs, long nowNs) {
        return mac != null && mac.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")
                && !"00:00:00:00:00:00".equals(mac) && !"FF:FF:FF:FF:FF:FF".equalsIgnoreCase(mac)
                && mac.equalsIgnoreCase(device) && sampleNs >= startNs && sampleNs <= nowNs
                && nowNs - startNs < SCAN_MS * 1_000_000L;
    }

    // Give the SDK exactly one well-bounded manufacturer AD element. A truncated
    // element must never let the parser consume a byte from the next AD field.
    static byte[] manufacturer(byte[] raw) {
        if (raw == null) return null;
        byte[] field = null;
        for (int pos = 0; pos < raw.length;) {
            int size = raw[pos] & 255;
            if (size == 0) break;
            if (size > raw.length - pos - 1) return null;
            if ((raw[pos + 1] & 255) == 255) {
                if (field != null || size < 7 || size > 127) return null;
                field = Arrays.copyOfRange(raw, pos, pos + size + 1);
            }
            pos += size + 1;
        }
        return field;
    }

    static int broadcast(byte[] field, int sdkType, int sdkLevel) {
        // TTLock 3.5.7 ExtendedBluetoothDevice recognizes these lock types.
        // Zero is also the Java default when no battery field was decoded.
        if (sdkType < 4 || sdkType > 8 || sdkLevel < 1 || sdkLevel > 100
                || field == null || field.length < 8 || (field[0] & 255) != field.length - 1
                || (field[1] & 255) != 255) return NO_AD;
        int index = field[2] == 5 && field[3] == 3 ? 6 : 11;
        return index < field.length && field[index] == sdkLevel ? 1000 + sdkLevel : NO_AD;
    }

    static String describe(int result) {
        if (result >= 0 && result <= 100) return "蓝牙实测 " + result + "%";
        if (result >= 1001 && result <= 1100) return "广播参考 " + (result-1000) + "% · 未验证";
        return switch (result) {
            case DENIED -> "请检查附近设备权限";
            case BLE_ERROR -> "蓝牙读取失败，请开启蓝牙并靠近门锁";
            case TIMEOUT -> "蓝牙读取超时";
            case BUSY -> "正在处理上一次查询";
            case AUTH -> "请用手机锁屏密码解锁后重试";
            case REIMPORT -> "请重新导入授权";
            case NO_AD -> "未取得有效广播，请靠近门锁或改用实测";
            default -> "接收已停止";
        };
    }

    static final class Requests {
        private final LinkedHashSet<Integer> recent = new LinkedHashSet<>();
        private int current;
        enum Decision { ACCEPT, IGNORE, BUSY }

        Decision offer(int id) {
            if (id <= 0 || id == current || !recent.add(id)) return Decision.IGNORE;
            if (recent.size() > 64) recent.remove(recent.iterator().next());
            if (current != 0) return Decision.BUSY;
            current = id;
            return Decision.ACCEPT;
        }

        boolean finish(int id) {
            if (id <= 0 || id != current) return false;
            current = 0;
            return true;
        }
    }
}
