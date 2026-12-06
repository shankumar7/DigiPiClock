package dev.digipiclock.app;

import android.graphics.Color;

/**
 * The looks the app can wear. The first one is the original and the default. One row per theme:
 * name | D(ark) or L(ight) | style | ground, surface, raised, line, ink, soft, accent, on-accent | second ground
 * Styles: F flat, C clay, G glass, K skeuomorphic, N neumorphic, O outline.
 * The colours are plain hex so a script can check their contrast.
 */
final class Theme {
    static final String[] TABLE = {
        "Bottle green|D|F|0C1310|131C18|1C2822|2B3A32|F2EDE1|A5ADA3|C9AA71|171207|",
        "Graphite|D|F|121212|1B1B1B|262626|333333|EDEDED|A6A6A6|E0A54A|1C1303|",
        "Espresso|D|F|16100C|1F1712|2B211A|3B2E24|F3E9DC|B3A494|D49A5C|1E1206|",
        "Oxblood|D|F|170C0D|211214|2D1A1C|40272A|F5E6E3|B9A09C|D9A08F|25100D|",
        "Harbour|D|F|0D1419|141D24|1D2932|2B3A45|EAF0F2|9DAAB2|D8BE8C|1B1508|",
        "Sage night|D|F|121612|1A201A|252D25|333E33|EDF0E6|A3AE9C|B8C79A|141B0D|",
        "Ivory|L|F|F6F1E7|FFFFFF|EDE6D6|DDD4C0|1E1B16|6B6558|2F5D46|FFFFFF|",
        "Paper|L|F|FAFAF7|FFFFFF|F0F0EA|E1E1D8|1B1B1B|66665F|8F620F|FFFFFF|",
        "Linen rose|L|F|FBF1EE|FFFFFF|F5E4DF|E8D2CB|2A1A17|7A625C|A8483C|FFFFFF|",
        "Mint cream|L|F|EFF6F1|FFFFFF|E1EEE5|CFE0D5|14241B|55695C|2A7352|FFFFFF|",
        "Sand dune|L|F|F3EAD9|FBF5E9|E8DCC4|D8C9A9|2B2113|76684F|9A5724|FFFFFF|",
        "Clay peach|L|C|F4E3D7|FBEEE4|EDD6C6|E4C8B6|3A2218|7A5A4B|C4492A|FFFFFF|",
        "Clay sage|L|C|DCE6DA|E8F0E6|CDDACB|BFCFBD|1F2E22|4F6455|3F7550|FFFFFF|",
        "Clay lilac|L|C|E6DFF0|F0EBF6|D9D0E8|CBBFDD|2A2236|62577A|6F4F9C|FFFFFF|",
        "Clay butter|L|C|F3E9C6|FAF3DA|E8DAAE|DCCB98|33290E|6F6340|9A6414|FFFFFF|",
        "Clay night|D|C|2B2623|35302C|413B36|4E4741|F4EBE2|BDB1A5|E9A877|2A1608|",
        "Glass aurora|D|G|0A1F1D|12302C|1F4A43|2F6A60|EAF7F2|A8C8BF|9BE3C9|0A2A22|1E4A3C",
        "Glass dusk|D|G|261822|3A2331|5A3646|7A4A5F|F8EDEA|CDB2AF|F2B8A0|2A1209|4A2E3A",
        "Glass frost|L|G|DCE9EE|FFFFFF|F3F7F9|FFFFFF|1B2A33|4B5E69|2A6478|FFFFFF|F3E8F0",
        "Glass amber|D|G|1C1408|2C200D|453316|6A4D22|FBF1DD|C9B58E|F0C060|241802|3E2B10",
        "Glass pine|L|G|D8E8DC|FFFFFF|EEF5EF|FFFFFF|15281C|4A6050|2A6542|FFFFFF|EEF3DC",
        "Leather|D|K|2A1D15|3B2A1F|4C382A|1B120C|F1E4D2|C2AE96|E0AE62|2A1604|",
        "Brushed steel|L|K|D9DCDE|EDEFF0|C4C9CC|9CA3A8|1E2326|4A5257|9A4A14|FFFFFF|",
        "Walnut|D|K|2B1A10|3C2718|4E3522|1A0F08|F4E6D0|C6AE8E|EBC47E|2B1A05|",
        "Parchment|L|K|EADBB8|F4E8CB|DCC9A0|B8A175|33250F|66522F|8A3420|FFFFFF|",
        "Carbon|D|K|101010|1E1E1E|2C2C2C|050505|EDEDED|A8A8A8|D8B24A|1C1403|",
        "Soft light|L|N|E3E7EC|E3E7EC|D5DAE0|C3CAD2|20262C|55616B|2F6A55|FFFFFF|",
        "Soft dark|D|N|25282C|25282C|2F3338|1B1D20|E8EAEC|A0A6AB|C9AA71|1D1608|",
        "Ink and paper|L|O|F5F4EE|FFFFFF|F0EFE6|111111|111111|55554F|C23B16|FFFFFF|",
        "Amber terminal|D|O|0A0A07|12120D|1B1B14|FFB000|FFC247|C79B2E|FFB000|120C00|",
    };

    static final int FLAT = 0, CLAY = 1, GLASS = 2, SKEU = 3, NEU = 4, OUTLINE = 5;

    static String name(int i) {
        return TABLE[i].split("\\|", -1)[0];
    }

    static boolean light(int i) {
        return TABLE[i].split("\\|", -1)[1].equals("L");
    }

    static int style(int i) {
        return "FCGKNO".indexOf(TABLE[i].split("\\|", -1)[2]);
    }

    private static int hex(String s) {
        return Color.parseColor("#FF" + s);
    }

    /** Colours for the picture of a theme: ground, surface, accent. */
    static int[] swatch(int i) {
        String[] t = TABLE[i].split("\\|", -1);
        return new int[]{hex(t[3]), hex(t[4]), hex(t[9])};
    }

    static int mix(int a, int b, float amount) {
        return Color.rgb(Math.round(Color.red(a) * amount + Color.red(b) * (1 - amount)),
                Math.round(Color.green(a) * amount + Color.green(b) * (1 - amount)),
                Math.round(Color.blue(a) * amount + Color.blue(b) * (1 - amount)));
    }

    /** Sets every colour in Ui; call before anything is drawn. */
    static void apply(int i) {
        if (i < 0 || i >= TABLE.length) i = 0;
        String[] t = TABLE[i].split("\\|", -1);
        boolean light = t[1].equals("L");
        Ui.INDEX = i;
        Ui.LIGHT = light;
        Ui.STYLE = style(i);
        Ui.GROUND = hex(t[3]);
        Ui.SURFACE = hex(t[4]);
        Ui.RAISE = hex(t[5]);
        Ui.LINE = hex(t[6]);
        Ui.INK = hex(t[7]);
        Ui.SOFT = hex(t[8]);
        Ui.ACCENT = hex(t[9]);
        Ui.ON_ACCENT = hex(t[10]);
        Ui.GROUND2 = t[11].isEmpty() ? 0 : hex(t[11]);
        Ui.OK = light ? 0xFF2E7D4F : 0xFF93BF9C;
        Ui.WARN = light ? 0xFF9A5B00 : 0xFFDFA35A;
        Ui.BAD = light ? 0xFFB3402A : 0xFFD9806B;
        Ui.HAIR = (Ui.ACCENT & 0x00FFFFFF) | 0x33000000;
        Ui.RIPPLE = (Ui.INK & 0x00FFFFFF) | 0x2A000000;
        if (i == 0) { // the original, exactly as it was
            Ui.DEEP = 0xFF2A2C1F;
            Ui.SELECT = 0xFF3D3522;
            Ui.SHEET = 0xFF18231E;
            Ui.DIM = 0xFF5A4D30;
            Ui.SCRIM = 0xCC0C1310;
        } else {
            Ui.DEEP = mix(Ui.ACCENT, Ui.SURFACE, .16f);
            Ui.SELECT = mix(Ui.ACCENT, Ui.SURFACE, .22f);
            Ui.SHEET = Ui.STYLE == GLASS ? mix(Ui.SURFACE, Ui.GROUND, .9f) : mix(Ui.SURFACE, Ui.RAISE, .5f);
            Ui.DIM = mix(Ui.ACCENT, Ui.RAISE, .45f);
            Ui.SCRIM = (Ui.GROUND & 0x00FFFFFF) | 0xCC000000;
        }
    }
}
