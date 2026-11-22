package ch.usi.smb_backend.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import ch.usi.smb_backend.model.geo.GeoPoint;
import ch.usi.smb_backend.model.network.Level;
import ch.usi.smb_backend.model.network.Line;
import ch.usi.smb_backend.model.network.NetworkType;
import ch.usi.smb_backend.model.network.Operator;
import ch.usi.smb_backend.model.network.PathSegment;
import ch.usi.smb_backend.model.network.Station;
import ch.usi.smb_backend.model.network.StationId;
import ch.usi.smb_backend.repository.entity.LineEntity;
import ch.usi.smb_backend.repository.entity.PathSegmentEntity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

class ReferenceDataMapperTest {

	@Test
	void mapsACompleteLineAsItIs() {
		Line line = ReferenceDataMapper.toLine(
				lineRow("11:IC1", "IC1", "IC", "Schweizerische Bundesbahnen SBB", "11"));

		assertThat(line.name()).isEqualTo("IC1");
		assertThat(line.category()).isEqualTo("IC");
		assertThat(line.operator()).isEqualTo(new Operator("11", "Schweizerische Bundesbahnen SBB"));
	}

	@Test
	void namesALineWithoutVisibleLineByItsVehicleType() {
		Line line = ReferenceDataMapper.toLine(lineRow("85:11:", null, " ", null, null));

		assertThat(line.name()).isEqualTo("Train");
		assertThat(line.category()).isEqualTo("Train");
		assertThat(line.operator()).isEqualTo(new Operator("unknown", "unknown"));
	}

	@Test
	void keepsTheNameWhenOnlyTheCategoryIsMissing() {
		Line line = ReferenceDataMapper.toLine(lineRow("85:11:S12", "S12", null, "SBB", "11"));

		assertThat(line.name()).isEqualTo("S12");
		assertThat(line.category()).isEqualTo("Train");
	}

	@Test
	void namesTheOperatorByItsCodeWhenTheNameIsMissing() {
		Line line = ReferenceDataMapper.toLine(lineRow("11:IC1", "IC1", "IC", null, "11"));

		assertThat(line.operator()).isEqualTo(new Operator("11", "11"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"RAIL", "METRO", "TRAM", "ROAD", "WATER"})
	void readsTheNetworkValuesOfTheGoldDatabase(String network) {
		Station zurich = station("8503000", 8.5402, 47.3782);
		Station bern = station("8507000", 7.4391, 46.9490);
		PathSegmentEntity row = BeanUtils.instantiateClass(PathSegmentEntity.class);
		ReflectionTestUtils.setField(row, "segmentId", 1);
		ReflectionTestUtils.setField(row, "fromStationId", "8503000");
		ReflectionTestUtils.setField(row, "toStationId", "8507000");
		ReflectionTestUtils.setField(row, "network", network);

		PathSegment segment = ReferenceDataMapper.toSegment(
				row, Map.of(zurich.id(), zurich, bern.id(), bern));

		assertThat(segment.network()).isEqualTo(NetworkType.valueOf(network));
	}

	@Test
	void givesAPhase1PathTheHeightsOfItsStations() {
		PathSegment segment = segment(List.of(List.of(8.0, 47.0), List.of(8.3, 47.0)));

		assertThat(segment.geometry().points()).extracting(GeoPoint::heightM).containsExactly(400.0, 700.0);
	}

	@Test
	void givesAPointWithoutHeightTheStationHeightsInProportionToTheDistance() {
		// Same latitude: the middle point is a third of the way along.
		PathSegment segment = segment(List.of(List.of(8.0, 47.0), List.of(8.1, 47.0), List.of(8.3, 47.0)));

		assertThat(segment.geometry().points().get(1).heightM()).isCloseTo(500.0, within(0.01));
	}

	@Test
	void keepsTheHeightsThePathHas() {
		PathSegment segment = segment(List.of(List.of(8.0, 47.0, 410.0), List.of(8.3, 47.0, 690.0)));

		assertThat(segment.geometry().points()).extracting(GeoPoint::heightM).containsExactly(410.0, 690.0);
	}

	/** A segment from a station at 400 m (lon 8.0) to one at 700 m (lon 8.3). */
	private static PathSegment segment(List<List<Double>> points) {
		Station low = station("8500001", 8.0, 47.0, 400);
		Station high = station("8500002", 8.3, 47.0, 700);
		PathSegmentEntity row = BeanUtils.instantiateClass(PathSegmentEntity.class);
		ReflectionTestUtils.setField(row, "segmentId", 1);
		ReflectionTestUtils.setField(row, "fromStationId", "8500001");
		ReflectionTestUtils.setField(row, "toStationId", "8500002");
		ReflectionTestUtils.setField(row, "network", "RAIL");
		ReflectionTestUtils.setField(row, "points", points);
		return ReferenceDataMapper.toSegment(row, Map.of(low.id(), low, high.id(), high));
	}

	private static Station station(String id, double longitude, double latitude) {
		return station(id, longitude, latitude, 0);
	}

	private static Station station(String id, double longitude, double latitude, double heightM) {
		return new Station(new StationId(id), "ch:1:sloid:" + id, id, new GeoPoint(longitude, latitude, heightM), Level.UNKNOWN);
	}

	private static LineEntity lineRow(
			String lineId, String name, String category, String agencyName, String agencyCode) {
		LineEntity row = BeanUtils.instantiateClass(LineEntity.class);
		ReflectionTestUtils.setField(row, "lineId", lineId);
		ReflectionTestUtils.setField(row, "name", name);
		ReflectionTestUtils.setField(row, "category", category);
		ReflectionTestUtils.setField(row, "vehicleType", "TRAIN");
		ReflectionTestUtils.setField(row, "agencyName", agencyName);
		ReflectionTestUtils.setField(row, "agencyCode", agencyCode);
		return row;
	}
}
