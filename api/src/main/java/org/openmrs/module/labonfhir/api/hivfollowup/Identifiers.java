package org.openmrs.module.labonfhir.api.hivfollowup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.hl7.fhir.r4.model.Identifier;

/**
 * Identifier lists of resources built by FHIR2 can be unmodifiable (seen on eRegister: Task.identifier), so they are
 * never edited in place: a new list is built and set on the resource.
 */
final class Identifiers {

	private Identifiers() {
	}

	/** A modifiable copy of the identifiers without those of the given systems. */
	static List<Identifier> without(List<Identifier> identifiers, String... systems) {
		List<String> drop = Arrays.asList(systems);
		List<Identifier> result = new ArrayList<>();
		if (identifiers != null) {
			for (Identifier identifier : identifiers) {
				if (!drop.contains(identifier.getSystem())) {
					result.add(identifier);
				}
			}
		}
		return result;
	}

	/** A modifiable copy of the identifiers where the one of this system (if any) is replaced by system|value. */
	static List<Identifier> replaced(List<Identifier> identifiers, String system, String value) {
		List<Identifier> result = without(identifiers, system);
		result.add(new Identifier().setSystem(system).setValue(value));
		return result;
	}
}
