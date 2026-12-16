package com.stardust.autojs.core.ui.inflater.util;

import java.util.HashMap;
import java.util.ArrayList;

/**
 * Created by Stardust on 2017/11/3.
 */

public class Ids {

    private static final int FIRST_ID = 20161210;
    private static final HashMap<String, Integer> ids = new HashMap<>();
    private static final ArrayList<String> names = new ArrayList<>();

    public static String parseIdName(String idName) {
        if (idName.startsWith("@+id/")) {
            return idName.substring(5);
        } else if (idName.startsWith("@id/")) {
            return idName.substring(4);
        }
        return idName;
    }

    public static synchronized int parse(String name) {
        name = parseIdName(name);
        Integer id = ids.get(name);
        if (id == null) {
            id = FIRST_ID + names.size();
            names.add(name);
            ids.put(name, id);
        }
        return id;
    }

    /** Local, non-allocating lookup. Script IDs are not entries in Android's resource table. */
    public static synchronized String scriptIdName(int id) {
        int index = id - FIRST_ID;
        return index >= 0 && index < names.size() ? names.get(index) : null;
    }
}
