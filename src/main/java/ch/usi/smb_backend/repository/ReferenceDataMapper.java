package ch.usi.smb_backend.repository;

import ch.usi.smb_backend.model.geo.GeoPoint;
import ch.usi.smb_backend.model.geo.Polyline;
import ch.usi.smb_backend.model.network.Level;
import ch.usi.smb_backend.model.network.Line;
import ch.usi.smb_backend.model.network.NetworkType;
import ch.usi.smb_backend.model.network.Operator;
import ch.usi.smb_backend.model.network.PathSegment;
import ch.usi.smb_backend.model.network.Station;
import ch.usi.smb_backend.model.network.StationId;
import ch.usi.smb_backend.model.network.VehicleType;
import ch.usi.smb_backend.repository.entity.LineEntity;
import ch.usi.smb_backend.repository.entity.PathSegmentEntity;
import ch.usi.smb_backend.repository.entity.StationEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Turns reference rows (stations, lines, path segments) into model objects. */
final class ReferenceDataMapper {

	/** A station without elevation; path points without one take theirs from the stations. */
	private static final double UNKNOWN_HEIGHT_M = 0;
	private static final int LONGITUDE = 0;
	private static final int LATITUDE = 1;
	private static final int HEIGHT = 2;
	private static final int MINIMUM_PATH_POINTS = 2;
	private static final String UNKNOWN_AGENCY = "unknown";
	private static final String NO_SLOID = "";

	private ReferenceDataMapper() {
	}

	static Station toStation(StationEntity row) {
		double heightM = row.getElevation() == null ? UNKNOWN_HEIGHT_M : row.getElevation();
		return new Station(
				new StationId(row.getStationId()),
				// The data group's stations table allows NULL here too; "" means no SLOID.
				orElse(row.getSloid(), NO_SLOID),
				orElse(row.getName(), row.getStationId()),
				new GeoPoint(row.getLongitude(), row.getLatitude(), heightM),
				toLevel(row.getUnderground()));
	}

	/** Null until the gold database has stations.is_underground (see StationEntity). */
	private static Level toLevel(Boolean underground) {
		if (underground == null) {
			return Level.UNKNOWN;
		}
		return underground ? Level.UNDERGROUND : Level.SURFACE;
	}

	/**
	 * The data group's lines table allows NULL in its text columns: Istdaten has no visible line for
	 * some trips (e.g. special trains, line id {@code 85:11:}), and the data group keeps that NULL
	 * rather than inventing one. A missing category or name becomes the vehicle type, so such a trip
	 * shows as {@code Train 35970}; a missing agency name becomes its code.
	 */
	static Line toLine(LineEntity row) {
		VehicleType vehicleType = enumValue(VehicleType.class, row.getVehicleType(), "lines.vehicle_type");
		String category = orElse(row.getCategory(), vehicleType.label());
		String agencyCode = orElse(row.getAgencyCode(), UNKNOWN_AGENCY);
		return new Line(
				row.getLineId(),
				orElse(row.getName(), category),
				category,
				vehicleType,
				new Operator(agencyCode, orElse(row.getAgencyName(), agencyCode)));
	}

	private static String orElse(String value, String fallback) {
		return value == null || value.isBlank() ? fallback : value;
	}

	static PathSegment toSegment(PathSegmentEntity row, Map<StationId, Station> stations) {
		Station from = requiredStation(stations, row.getFromStationId(), row);
		Station to = requiredStation(stations, row.getToStationId(), row);
		return new PathSegment(
				row.getSegmentId(),
				from,
				to,
				enumValue(NetworkType.class, row.getNetwork(), "path_segments.network"),
				toPolyline(row.getPoints(), from, to),
				row.isEstimated(),
				Boolean.TRUE.equals(row.getHasTunnel()));
	}

	/**
	 * A path with fewer than two points becomes the straight line between its stations. A point
	 * without a height ({@code [lon, lat]}, as in every phase 1 path) gets one from the two stations'
	 * elevations, in proportion to how far along the path it is: the start station's height at the
	 * start, the end station's at the end.
	 */
	private static Polyline toPolyline(List<List<Double>> points, Station from, Station to) {
		if (points == null || points.size() < MINIMUM_PATH_POINTS) {
			return Polyline.straight(from.location(), to.location());
		}
		double[] distancesM = distancesAlong(points);
		double lengthM = distancesM[distancesM.length - 1];
		double startHeightM = from.location().heightM();
		double endHeightM = to.location().heightM();
		List<GeoPoint> located = new ArrayList<>();
		for (int i = 0; i < points.size(); i++) {
			List<Double> point = points.get(i);
			double share = lengthM == 0 ? 0 : distancesM[i] / lengthM;
			double heightM = point.size() > HEIGHT
					? point.get(HEIGHT)
					: startHeightM + (endHeightM - startHeightM) * share;
			located.add(new GeoPoint(point.get(LONGITUDE), point.get(LATITUDE), heightM));
		}
		return Polyline.of(located);
	}

	/** Distance from the first point to every point, along the ground. */
	private static double[] distancesAlong(List<List<Double>> points) {
		double[] distancesM = new double[points.size()];
		for (int i = 1; i < points.size(); i++) {
			distancesM[i] = distancesM[i - 1] + groundPoint(points.get(i - 1)).distanceTo(groundPoint(points.get(i)));
		}
		return distancesM;
	}

	private static GeoPoint groundPoint(List<Double> point) {
		return new GeoPoint(point.get(LONGITUDE), point.get(LATITUDE), UNKNOWN_HEIGHT_M);
	}

	private static Station requiredStation(Map<StationId, Station> stations, String id, PathSegmentEntity row) {
		Station station = stations.get(new StationId(id));
		if (station == null) {
			throw new IllegalStateException("path segment " + row.getSegmentId() + " refers to unknown station " + id);
		}
		return station;
	}

	/** An unknown value stops the start-up with a clear message, so it's noticed at once. */
	private static <E extends Enum<E>> E enumValue(Class<E> type, String value, String column) {
		try {
			return Enum.valueOf(type, value);
		} catch (IllegalArgumentException | NullPointerException unknown) {
			throw new IllegalStateException(column + " has a value the backend doesn't know: '" + value + "'", unknown);
		}
	}
}
