package com.projectt48.logFacility.enums;/*
 *
 */

import java.util.HashMap;

// TODO: Auto-generated Javadoc
public enum enumLength {

    idShort(5),

    idMedium(15),

    idLong(20);

    private static final HashMap<Object, Object> map = new HashMap<>();

    static {
        for (enumLength length : enumLength.values()) {
            map.put(length.value, length);
        }
    }

    private final int value;

    enumLength(int i) {
        this.value = i;
    }

    public static enumLength valueOf(int pageType) {
        return (enumLength) map.get(pageType);
    }

    public int getValue() {
        return value;
    }
}
