package dev.aircrafts.runway;

import org.bukkit.Material;

/**
 * Pure deterministic layout and ICAO/FAA aviation marking generator for realistic straight runways.
 * Computes exact surface material and lighting for every {@code (along, lateral)} block coordinate
 * of a runway of any length (default 2000 blocks) and width (default 21 blocks).
 */
public final class RunwayPattern {

    public static final int DEFAULT_LENGTH = 2500;
    public static final int DEFAULT_WIDTH = 35;
    public static final int MIN_LENGTH = 100;
    public static final int MAX_LENGTH = 5000;
    public static final int MIN_WIDTH = 11;
    public static final int MAX_WIDTH = 65;
    public static final int SHOULDER_WIDTH = 3;
    public static final int CLEAR_HEIGHT = 12;

    /**
     * Cardinal straight runway heading (aligned cleanly to Minecraft block axes).
     */
    public enum CardinalHeading {
        NORTH(0, -1, 1, 0, "36", "18"),
        EAST(1, 0, 0, 1, "09", "27"),
        SOUTH(0, 1, -1, 0, "18", "36"),
        WEST(-1, 0, 0, -1, "27", "09");

        private final int forwardX;
        private final int forwardZ;
        private final int rightX;
        private final int rightZ;
        private final String startDesignation;
        private final String oppositeDesignation;

        CardinalHeading(int forwardX, int forwardZ, int rightX, int rightZ,
                        String startDesignation, String oppositeDesignation) {
            this.forwardX = forwardX;
            this.forwardZ = forwardZ;
            this.rightX = rightX;
            this.rightZ = rightZ;
            this.startDesignation = startDesignation;
            this.oppositeDesignation = oppositeDesignation;
        }

        public int forwardX() { return forwardX; }
        public int forwardZ() { return forwardZ; }
        public int rightX() { return rightX; }
        public int rightZ() { return rightZ; }
        public String startDesignation() { return startDesignation; }
        public String oppositeDesignation() { return oppositeDesignation; }

        /**
         * Snaps Minecraft yaw (0=South, 90=West, 180=North, 270/-90=East) to the nearest cardinal axis.
         */
        public static CardinalHeading fromYaw(float yaw) {
            double norm = ((yaw % 360.0) + 360.0) % 360.0;
            if (norm >= 315.0 || norm < 45.0) {
                return SOUTH;
            } else if (norm < 135.0) {
                return WEST;
            } else if (norm < 225.0) {
                return NORTH;
            } else {
                return EAST;
            }
        }
    }

    // 5-wide x 7-tall crisp pixel font for runway numbers (0, 1, 2, 3, 6, 7, 8, 9)
    private static final String[][] DIGITS = new String[10][];
    static {
        DIGITS[0] = new String[]{
                "#####",
                "#...#",
                "#...#",
                "#...#",
                "#...#",
                "#...#",
                "#####"
        };
        DIGITS[1] = new String[]{
                "..#..",
                ".##..",
                "..#..",
                "..#..",
                "..#..",
                "..#..",
                "#####"
        };
        DIGITS[2] = new String[]{
                "#####",
                "....#",
                "....#",
                "#####",
                "#....",
                "#....",
                "#####"
        };
        DIGITS[3] = new String[]{
                "#####",
                "....#",
                "....#",
                "#####",
                "....#",
                "....#",
                "#####"
        };
        DIGITS[6] = new String[]{
                "#####",
                "#....",
                "#....",
                "#####",
                "#...#",
                "#...#",
                "#####"
        };
        DIGITS[7] = new String[]{
                "#####",
                "....#",
                "...#.",
                "..#..",
                ".#...",
                ".#...",
                ".#..."
        };
        DIGITS[8] = new String[]{
                "#####",
                "#...#",
                "#...#",
                "#####",
                "#...#",
                "#...#",
                "#####"
        };
        DIGITS[9] = new String[]{
                "#####",
                "#...#",
                "#...#",
                "#####",
                "....#",
                "....#",
                "#####"
        };
    }

    private RunwayPattern() {}

    /**
     * Determines the surface block material at lengthwise offset {@code along} ({@code 0 <= along < length})
     * and lateral offset {@code lateral} ({@code -(halfWidth + SHOULDER_WIDTH) <= lateral <= +(halfWidth + SHOULDER_WIDTH)}).
     */
    public static Material surfaceMaterialAt(int along, int lateral, int length, int halfWidth, CardinalHeading heading) {
        int absLat = Math.abs(lateral);
        int blastPadLen = Math.min(20, Math.max(8, length / 50));

        // 1. Paved shoulders & runway edge lighting outside main pavement
        if (absLat > halfWidth) {
            // Runway edge lights along inner shoulder every 20 blocks
            if (absLat == halfWidth + 1 && along >= blastPadLen && along < length - blastPadLen && along % 20 == 0) {
                return Material.SEA_LANTERN;
            }
            // PAPI approach lights (4-light bar on left side near touchdown zones)
            if (lateral == -(halfWidth + 2)) {
                int papiNear = blastPadLen + 120;
                int papiFar = length - blastPadLen - 120;
                if (Math.abs(along - papiNear) <= 1 || Math.abs(along - papiFar) <= 1) {
                    return Material.SEA_LANTERN;
                }
            }
            return Material.GRAY_CONCRETE;
        }

        // 2. Blast pads / stopways at both ends with yellow chevron stripes
        if (along < blastPadLen || along >= length - blastPadLen) {
            int padDist = (along < blastPadLen) ? along : (length - 1 - along);
            if ((padDist + absLat) % 8 == 0 && absLat >= 1 && absLat <= halfWidth - 1) {
                return Material.YELLOW_CONCRETE;
            }
            return Material.GRAY_CONCRETE;
        }

        // 3. Threshold lights (green at start end, red at far end)
        if (along == blastPadLen) {
            if (absLat <= halfWidth - 1 && absLat % 2 == 0) {
                return Material.SEA_LANTERN;
            }
            return Material.WHITE_CONCRETE;
        }
        if (along == length - blastPadLen - 1) {
            if (absLat <= halfWidth - 1 && absLat % 2 == 0) {
                return Material.SEA_LANTERN;
            }
            return Material.WHITE_CONCRETE;
        }

        // 4. Continuous white side stripes (1 block inside runway edges)
        if (absLat == halfWidth - 1) {
            return Material.WHITE_CONCRETE;
        }

        // Distance from nearest runway threshold (0 at threshold bar)
        int distFromStart = along - blastPadLen;
        int distFromEnd = (length - 1 - blastPadLen) - along;
        int distFromNearestEnd = Math.min(distFromStart, distFromEnd);

        // 5. Threshold "Piano Keys" markings (rows 3..18 from each threshold)
        if (distFromNearestEnd >= 3 && distFromNearestEnd <= 18) {
            if (absLat >= 2 && absLat <= halfWidth - 2 && absLat % 2 == 0) {
                return Material.WHITE_CONCRETE;
            }
            return Material.BLACK_CONCRETE;
        }

        // 6. Runway Designation Numbers (e.g. "36" at start end, "18" at far end)
        if (distFromStart >= 24 && distFromStart <= 37) {
            if (isDesignationPixel(heading.startDesignation(), distFromStart - 24, lateral, false)) {
                return Material.WHITE_CONCRETE;
            }
            return Material.BLACK_CONCRETE;
        }
        if (distFromEnd >= 24 && distFromEnd <= 37) {
            if (isDesignationPixel(heading.oppositeDesignation(), distFromEnd - 24, -lateral, false)) {
                return Material.WHITE_CONCRETE;
            }
            return Material.BLACK_CONCRETE;
        }

        // 7. Embedded centerline lights every 40 blocks
        if (lateral == 0 && distFromStart > 42 && distFromEnd > 42 && along % 40 == 0) {
            return Material.SEA_LANTERN;
        }

        // 8. Dashed white centerline (18 blocks white, 12 blocks gap)
        if (lateral == 0 && distFromStart >= 42 && distFromEnd >= 42) {
            if ((distFromStart - 42) % 30 < 18) {
                return Material.WHITE_CONCRETE;
            }
        }

        // 9. Aiming Point Markers (bold white blocks ~150m from each threshold)
        if (distFromNearestEnd >= 140 && distFromNearestEnd <= 165) {
            int aimOuter = Math.min(halfWidth >= 14 ? 8 : 6, halfWidth - 2);
            if (absLat >= 4 && absLat <= aimOuter) {
                return Material.WHITE_CONCRETE;
            }
        }

        // 10. Touchdown Zone Markers (pairs/triples of white bars at 75m, 230m, 310m, 390m)
        if (length >= 600) {
            for (int tdz : new int[]{75, 230, 310, 390}) {
                if (distFromNearestEnd >= tdz && distFromNearestEnd <= tdz + 14) {
                    if (absLat == 4 || absLat == 6 || (halfWidth >= 14 && absLat == 8)) {
                        return Material.WHITE_CONCRETE;
                    }
                }
            }
        }

        // 11. Subtle tire rubber marks around touchdown aiming zone
        if (distFromNearestEnd >= 80 && distFromNearestEnd <= 220 && absLat >= 1 && absLat <= 3
                && ((along * 31 + lateral * 17) & 7) == 0) {
            return Material.BLACK_TERRACOTTA;
        }

        // Default asphalt pavement
        return Material.BLACK_CONCRETE;
    }

    /**
     * Optional decorative glass lens placed at {@code runwayY + 1} on top of threshold / edge / PAPI lights
     * (flat carpet/no collision where aircraft rolls, or stained glass only on non-rolling shoulders!).
     */
    public static Material aboveSurfaceAccentAt(int along, int lateral, int length, int halfWidth) {
        int absLat = Math.abs(lateral);
        int blastPadLen = Math.min(20, Math.max(8, length / 50));

        // Edge light markers on outer shoulder (carpet keeps it completely flush & non-blocking)
        if (absLat == halfWidth + 1 && along >= blastPadLen && along < length - blastPadLen && along % 20 == 0) {
            if (along >= length - blastPadLen - 300) {
                return Material.YELLOW_CARPET; // Amber caution zone in final 300m of runway!
            }
            return Material.WHITE_CARPET;
        }

        // Threshold lights flush with green/red carpet
        if (along == blastPadLen && absLat <= halfWidth - 1 && absLat % 2 == 0) {
            return Material.LIME_CARPET;
        }
        if (along == length - blastPadLen - 1 && absLat <= halfWidth - 1 && absLat % 2 == 0) {
            return Material.RED_CARPET;
        }

        // PAPI 4-light visual glide indicator on left outer shoulder (2 white, 2 red)
        if (lateral == -(halfWidth + 2)) {
            int papiNear = blastPadLen + 120;
            int papiFar = length - blastPadLen - 120;
            if (along == papiNear - 1 || along == papiFar - 1) {
                return Material.WHITE_CARPET;
            }
            if (along == papiNear + 1 || along == papiFar + 1) {
                return Material.RED_CARPET;
            }
        }

        return null;
    }

    /**
     * Renders a 2-digit runway designation (stretched 2x lengthwise for realistic aircraft readability).
     */
    private static boolean isDesignationPixel(String designation, int rowOffset, int lateral, boolean mirror) {
        if (designation == null || designation.length() != 2) {
            return false;
        }
        int fontRow = 6 - (rowOffset / 2); // Top of digit points down the runway
        if (fontRow < 0 || fontRow > 6) {
            return false;
        }
        // Left digit at lateral -6..-2, right digit at lateral +2..+6
        int digitIndex;
        int fontCol;
        int lat = mirror ? -lateral : lateral;
        if (lat >= -6 && lat <= -2) {
            digitIndex = 0;
            fontCol = lat + 6;
        } else if (lat >= 2 && lat <= 6) {
            digitIndex = 1;
            fontCol = lat - 2;
        } else {
            return false;
        }

        int d = designation.charAt(digitIndex) - '0';
        if (d < 0 || d > 9 || DIGITS[d] == null) {
            return false;
        }
        return DIGITS[d][fontRow].charAt(fontCol) == '#';
    }
}
