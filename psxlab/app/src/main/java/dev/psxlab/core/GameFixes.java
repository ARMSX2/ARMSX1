package dev.psxlab.core;

import java.util.Locale;

/** Corrections for faults in a game itself, by disc serial. Every other game runs untouched. */
public final class GameFixes {
    private GameFixes(){}
    /**
     * Nage Libre - Rasen no Soukoku draws its story screens from line 8 down and blacks out only the
     * bottom 8 lines. The top 8 keep whatever the previous menu left there, a blue bar. A TV hid it.
     */
    public static boolean staleTopLines(String serial){
        return serial!=null&&serial.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]","").equals("SLPS00692");
    }
}
