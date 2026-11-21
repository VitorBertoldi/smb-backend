package ch.usi.smb_backend.model.network;

import java.util.Locale;

/** What kind of vehicle serves a line; mirrors {@code lines.vehicle_type}. */
public enum VehicleType {
	TRAIN,
	RACK_RAILWAY,
	METRO,
	TRAM,
	BUS,
	BOAT,
	FUNICULAR,
	CABLE_CAR;

	/** For people: {@code "Train"}, {@code "Rack railway"}, {@code "Cable car"}. */
	public String label() {
		String words = name().replace('_', ' ').toLowerCase(Locale.ROOT);
		return Character.toUpperCase(words.charAt(0)) + words.substring(1);
	}
}
