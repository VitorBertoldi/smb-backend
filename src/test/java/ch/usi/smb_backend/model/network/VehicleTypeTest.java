package ch.usi.smb_backend.model.network;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class VehicleTypeTest {

	@ParameterizedTest
	@CsvSource({"TRAIN, Train", "RACK_RAILWAY, Rack railway", "CABLE_CAR, Cable car", "BUS, Bus"})
	void hasALabelForPeople(VehicleType type, String label) {
		assertThat(type.label()).isEqualTo(label);
	}
}
