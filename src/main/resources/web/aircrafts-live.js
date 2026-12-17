/*
 * Aircrafts Real-Time 60 FPS BlueMap Live Boeing 787 Tracker
 * Polls assets/aircrafts-live.json and smoothly interpolates Boeing 787 markers
 * and flight-path lines inside BlueMap's Three.js scene.
 */
(function () {
    const MARKER_SET_ID = "aircrafts-live-flights";
    const DATA_URL = "assets/aircrafts-live.json";
    const POLL_INTERVAL_MS = 250;
    const MAX_EXTRAPOLATION_SEC = 0.6;

    let latestPayload = null;
    let payloadReceivedAt = 0;
    let pollInFlight = false;
    let hadActiveFlightsOnMap = false;

    function getCurrentMapId() {
        const bm = window.bluemap;
        if (!bm || !bm.mapViewer || !bm.mapViewer.map || !bm.mapViewer.map.data) {
            return null;
        }
        return bm.mapViewer.map.data.id || null;
    }

    function buildMarkerSetPayload(label, flights) {
        const markers = {};
        for (const f of flights) {
            markers[f.planeId] = {
                type: "html",
                label: f.planeLabel,
                position: { x: f.x, y: f.y, z: f.z },
                anchor: { x: 16, y: 16 },
                html: f.html,
                listed: true,
                sorting: 0
            };

            if (f.hasDest) {
                if (f.showLine) {
                    markers[f.routeId] = {
                        type: "line",
                        label: f.routeLabel,
                        position: { x: f.x, y: f.y, z: f.z },
                        line: [
                            { x: f.x, y: f.y, z: f.z },
                            { x: f.destX, y: f.destY, z: f.destZ }
                        ],
                        lineWidth: 3,
                        lineColor: f.lineColor,
                        depthTest: false,
                        listed: false,
                        sorting: 1
                    };
                }
                markers[f.destId] = {
                    type: "poi",
                    label: f.destLabel,
                    detail: f.destDetail,
                    position: { x: f.destX, y: f.destY, z: f.destZ },
                    listed: true,
                    sorting: 2
                };
            }
        }

        return {
            label: label || "Boeing 787 Flights (Aircrafts)",
            toggleable: true,
            defaultHidden: false,
            sorting: 0,
            markers: markers
        };
    }

    async function pollLiveFlights() {
        if (pollInFlight) return;
        const bm = window.bluemap;
        const mapId = getCurrentMapId();
        if (!bm || !bm.mapViewer || !bm.mapViewer.markers || !mapId) {
            return;
        }

        pollInFlight = true;
        try {
            const resp = await fetch(DATA_URL + "?t=" + Date.now(), { cache: "no-store" });
            if (!resp.ok) return;
            const data = await resp.json();
            latestPayload = data;
            payloadReceivedAt = performance.now();

            const flights = (data && data.maps && data.maps[mapId]) ? data.maps[mapId] : [];
            const root = bm.mapViewer.markers;

            if (flights.length > 0) {
                const payload = buildMarkerSetPayload(data.label, flights);
                root.updateMarkerSetFromData(MARKER_SET_ID, payload);
                hadActiveFlightsOnMap = true;
                bm.mapViewer.redraw();
            } else if (hadActiveFlightsOnMap) {
                const existing = root.markerSets.get(MARKER_SET_ID);
                if (existing) {
                    existing.updateMarkersFromData({});
                    bm.mapViewer.redraw();
                }
                hadActiveFlightsOnMap = false;
            }
        } catch (_err) {
            // Silently ignore transient fetch errors
        } finally {
            pollInFlight = false;
        }
    }

    function animateLoop(now) {
        requestAnimationFrame(animateLoop);

        const bm = window.bluemap;
        const mapId = getCurrentMapId();
        if (!bm || !bm.mapViewer || !bm.mapViewer.markers || !mapId || !latestPayload || !latestPayload.maps) {
            return;
        }

        const flights = latestPayload.maps[mapId];
        if (!flights || flights.length === 0) {
            return;
        }

        const markerSet = bm.mapViewer.markers.markerSets.get(MARKER_SET_ID);
        if (!markerSet) {
            return;
        }

        const elapsedSec = Math.max(0, Math.min(MAX_EXTRAPOLATION_SEC, (now - payloadReceivedAt) / 1000.0));
        let changed = false;

        for (const f of flights) {
            const ix = f.x + f.vx * elapsedSec;
            const iy = f.y + f.vy * elapsedSec;
            const iz = f.z + f.vz * elapsedSec;

            const planeMarker = markerSet.markers.get(f.planeId);
            if (planeMarker && planeMarker.position) {
                planeMarker.position.set(ix, iy, iz);
                if (planeMarker.html !== f.html) {
                    planeMarker.html = f.html;
                }
                changed = true;
            }

            if (f.hasDest && f.showLine) {
                const routeMarker = markerSet.markers.get(f.routeId);
                if (routeMarker && routeMarker.position && typeof routeMarker.setLine === "function") {
                    routeMarker.position.set(ix, iy, iz);
                    routeMarker.setLine([0, 0, 0, f.destX - ix, f.destY - iy, f.destZ - iz]);
                    changed = true;
                }
            }
        }

        if (changed) {
            bm.mapViewer.redraw();
        }
    }

    setInterval(pollLiveFlights, POLL_INTERVAL_MS);
    requestAnimationFrame(animateLoop);
})();
