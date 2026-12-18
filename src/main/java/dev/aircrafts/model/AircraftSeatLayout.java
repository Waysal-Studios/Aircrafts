package dev.aircrafts.model;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

/**
 * Deterministic 3D seat & interaction hitbox geometry for the Short Boeing 787 Dreamliner:
 * <ul>
 *   <li>1 Cockpit Pilot Seat (behind the 4-pane wrap-around cockpit windshield)</li>
 *   <li>10 Passenger Seats (5 rows x 2 window sides: 1A/1B through 5A/5B)</li>
 *   <li>2 Clickable Interaction Hitboxes (Cockpit Area at nose + Passenger Cabin mid-fuselage)</li>
 * </ul>
 *
 * <p>All local coordinates are expressed in blocks relative to the aircraft's 3D pivot
 * {@code (x, y + pivotHeightBlocks, z)} with {@code +Z} forward (nose), {@code +Y} up,
 * and {@code +X} port/left.</p>
 */
public final class AircraftSeatLayout {

    public static final int PASSENGER_SEAT_COUNT = 10;
    public static final int TOTAL_SEATS = 1 + PASSENGER_SEAT_COUNT;

    public record SeatSpec(String code, float localX, float localY, float localZ) {}

    /** Effective scale multiplier baked into model display.fixed.scale ([1.5, 1.5, 1.5]). */
    public static final float FIXED_DISPLAY_SCALE_MULTIPLIER = 1.5f;

    /** Pilot seat centered inside the cockpit behind the glass dashboard (eyes at model Y≈7.8, center of windshield). */
    public static final SeatSpec PILOT_SEAT = new SeatSpec("COCKPIT", 0.0f, -1.25f, 7.88f);

    /** 10 passenger seats arranged in 5 rows x 2 sides aligned with the 5 sculpted leather seat rows & oval windows. */
    public static final List<SeatSpec> PASSENGER_SEATS = List.of(
            new SeatSpec("1A",  1.30f, -1.65f,  4.87f),
            new SeatSpec("1B", -1.30f, -1.65f,  4.87f),
            new SeatSpec("2A",  1.30f, -1.65f,  2.62f),
            new SeatSpec("2B", -1.30f, -1.65f,  2.62f),
            new SeatSpec("3A",  1.30f, -1.65f,  0.37f),
            new SeatSpec("3B", -1.30f, -1.65f,  0.37f),
            new SeatSpec("4A",  1.30f, -1.65f, -1.88f),
            new SeatSpec("4B", -1.30f, -1.65f, -1.88f),
            new SeatSpec("5A",  1.30f, -1.65f, -4.13f),
            new SeatSpec("5B", -1.30f, -1.65f, -4.13f)
    );

    /** Local offset of the Cockpit Area click hitbox (ground-reachable at front nose/cockpit). */
    public static final Vector3f COCKPIT_HITBOX_OFFSET = new Vector3f(0.0f, -4.5f, 8.0f);

    /** Local offset of the Passenger Cabin click hitbox (ground-reachable at mid-fuselage). */
    public static final Vector3f CABIN_HITBOX_OFFSET = new Vector3f(0.0f, -4.5f, 0.5f);

    /** Local offset of the floating status banner shown while parked. */
    public static final Vector3f PARKED_LABEL_OFFSET = new Vector3f(0.0f, 3.0f, 8.0f);

    /** Left & right GEnx turbofan engine exhaust offsets for jet contrail / thrust particles. */
    public static final Vector3f LEFT_ENGINE_EXHAUST_OFFSET = new Vector3f(4.5f, -2.8f, -1.35f);
    public static final Vector3f RIGHT_ENGINE_EXHAUST_OFFSET = new Vector3f(-4.5f, -2.8f, -1.35f);

    private AircraftSeatLayout() {}

    /**
     * Builds the JOML rotation quaternion matching Minecraft's coordinate convention
     * ({@code yaw=0 => +Z}, {@code pitch<0 => nose up}, {@code roll>0 => bank right}).
     */
    public static Quaternionf buildRotation(float minecraftYawDeg, float minecraftPitchDeg, float rollDeg) {
        return new Quaternionf()
                .rotateY((float) Math.toRadians(-minecraftYawDeg))
                .rotateX((float) Math.toRadians(minecraftPitchDeg))
                .rotateZ((float) Math.toRadians(rollDeg));
    }

    /**
     * Transforms a local aircraft offset into world offset using the aircraft's rotation quaternion.
     */
    public static Vector3f rotateLocal(Quaternionf rotation, float localX, float localY, float localZ) {
        return rotation.transform(new Vector3f(localX, localY, localZ));
    }
}
