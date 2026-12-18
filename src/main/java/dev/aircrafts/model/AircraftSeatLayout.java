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

    /** Pilot seat directly behind the transparent 787 cockpit windshield, above the sloped nose cone. */
    public static final SeatSpec PILOT_SEAT = new SeatSpec("COCKPIT", 0.0f, -1.05f, 5.45f);

    /** 10 passenger seats arranged in 5 rows x 2 sides aligned with the 5 cabin windows per side. */
    public static final List<SeatSpec> PASSENGER_SEATS = List.of(
            new SeatSpec("1A",  0.85f, -1.35f,  3.25f),
            new SeatSpec("1B", -0.85f, -1.35f,  3.25f),
            new SeatSpec("2A",  0.85f, -1.35f,  1.75f),
            new SeatSpec("2B", -0.85f, -1.35f,  1.75f),
            new SeatSpec("3A",  0.85f, -1.35f,  0.25f),
            new SeatSpec("3B", -0.85f, -1.35f,  0.25f),
            new SeatSpec("4A",  0.85f, -1.35f, -1.25f),
            new SeatSpec("4B", -0.85f, -1.35f, -1.25f),
            new SeatSpec("5A",  0.85f, -1.35f, -2.75f),
            new SeatSpec("5B", -0.85f, -1.35f, -2.75f)
    );

    /** Local offset of the Cockpit Area click hitbox (nose / front door). */
    public static final Vector3f COCKPIT_HITBOX_OFFSET = new Vector3f(0.0f, -2.4f, 5.6f);

    /** Local offset of the Passenger Cabin click hitbox (mid-fuselage). */
    public static final Vector3f CABIN_HITBOX_OFFSET = new Vector3f(0.0f, -2.4f, 0.25f);

    /** Local offset of the floating status banner shown while parked. */
    public static final Vector3f PARKED_LABEL_OFFSET = new Vector3f(0.0f, 2.2f, 5.5f);

    /** Left & right GEnx turbofan engine exhaust offsets for jet contrail / thrust particles. */
    public static final Vector3f LEFT_ENGINE_EXHAUST_OFFSET = new Vector3f(3.0f, -1.85f, -0.5f);
    public static final Vector3f RIGHT_ENGINE_EXHAUST_OFFSET = new Vector3f(-3.0f, -1.85f, -0.5f);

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
