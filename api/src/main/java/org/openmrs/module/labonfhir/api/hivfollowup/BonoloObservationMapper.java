package org.openmrs.module.labonfhir.api.hivfollowup;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import org.hl7.fhir.r4.model.Type;
import org.openmrs.Concept;
import org.openmrs.ConceptDatatype;
import org.openmrs.ConceptNumeric;
import org.openmrs.Encounter;
import org.openmrs.EncounterProvider;
import org.openmrs.Obs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The Bonolo Health section of the HIV Treatment and Care Follow Up form: one Observation per configured member that
 * has a value, and one parent Observation (the obs group) with hasMember pointing to them.
 * <p>
 * Edits: Bahmni voids the old obs and saves new ones. A voided group or a voided configured member is sent again as
 * status entered-in-error (same id), so the FHIR server retracts what it was sent before. Voided obs never carry data
 * into a final Observation.
 * <p>
 * Other questions of the form listed in labonfhir.hivFollowUp.formFields (e.g. Return visit date) are sent as
 * standalone Observations, outside any group, with the same retraction rule, but only when the encounter has a
 * Bonolo Health section to send (otherwise every HIV client would be pushed).
 * <p>
 * References are written as Type/uuid; the bundle builder turns them into urn:uuid references.
 */
@Component
public class BonoloObservationMapper {

	private static final Logger log = LoggerFactory.getLogger(BonoloObservationMapper.class);

	@Autowired
	private HivFollowUpConfig config;

	@Autowired
	private ConceptCodings conceptCodings;

	public BonoloObservationMapper() {
	}

	BonoloObservationMapper(HivFollowUpConfig config, ConceptCodings conceptCodings) {
		this.config = config;
		this.conceptCodings = conceptCodings;
	}

	/** True if the encounter has obs (voided or not) of the configured form. */
	public boolean hasFormObs(Encounter encounter) {
		String form = config.getFormName();
		return encounter.getAllObs(true).stream().anyMatch(o -> isFromForm(o, form));
	}

	/**
	 * Observations for every Bonolo Health group of the form in the encounter (parents first, then members), followed
	 * by the configured other questions of the form.
	 */
	public List<Observation> map(Encounter encounter) {
		String form = config.getFormName();
		String groupUuid = config.getBonoloGroupConceptUuid();
		List<String> fields = config.getBonoloFieldUuids();
		IdentifierSystems systems = config.getIdentifierSystems();
		CodeableConcept category = config.getObservationCategory();
		List<Reference> performers = performers(encounter);

		List<Obs> groups = encounter.getAllObs(true).stream().filter(o -> o.getObsGroup() == null)
		        .filter(o -> o.getConcept() != null && groupUuid.equals(o.getConcept().getUuid()))
		        .filter(o -> isFromForm(o, form)).sorted(Comparator.comparing(Obs::getUuid))
		        .collect(Collectors.toList());

		List<Observation> result = new ArrayList<>();
		for (Obs group : groups) {
			boolean groupVoided = Boolean.TRUE.equals(group.getVoided());
			List<Obs> members = members(group, fields);
			List<Observation> memberObservations = new ArrayList<>();
			for (Obs member : members) {
				boolean retract = groupVoided || Boolean.TRUE.equals(member.getVoided());
				Type value = value(member);
				if (value == null) {
					continue; // only members that have a value are sent
				}
				Observation observation = base(member, encounter, systems, category, performers);
				observation.setValue(value);
				observation.setStatus(retract ? Observation.ObservationStatus.ENTEREDINERROR
				        : Observation.ObservationStatus.FINAL);
				memberObservations.add(observation);
			}
			if (!groupVoided && memberObservations.isEmpty()) {
				log.debug("Bonolo Health group {} has no configured member with a value; not sent", group.getUuid());
				continue;
			}
			Observation parent = base(group, encounter, systems, category, performers);
			parent.setStatus(groupVoided ? Observation.ObservationStatus.ENTEREDINERROR
			        : Observation.ObservationStatus.FINAL);
			for (Observation member : memberObservations) {
				// a retracted member stays out of a live group; a retracted group keeps them all
				if (groupVoided || member.getStatus() == Observation.ObservationStatus.FINAL) {
					parent.addHasMember(new Reference("Observation/" + member.getIdElement().getIdPart()));
				}
			}
			result.add(parent);
			result.addAll(memberObservations);
		}
		if (!result.isEmpty()) { // only with a Bonolo Health section: other HIV clients are not sent
			result.addAll(formFields(encounter, form, groupUuid, systems, category, performers));
		}
		return result;
	}

	/** Obs of the form whose concept is in formFields, outside the Bonolo Health group, in configured order. */
	private List<Observation> formFields(Encounter encounter, String form, String groupUuid, IdentifierSystems systems,
	        CodeableConcept category, List<Reference> performers) {
		List<Observation> result = new ArrayList<>();
		List<Obs> all = encounter.getAllObs(true).stream().filter(o -> isFromForm(o, form))
		        .filter(o -> o.getObsGroup() == null || o.getObsGroup().getConcept() == null
		                || !groupUuid.equals(o.getObsGroup().getConcept().getUuid()))
		        .collect(Collectors.toList());
		for (String uuid : config.getFormFieldUuids()) {
			List<Obs> matches = all.stream().filter(o -> o.getConcept() != null && uuid.equals(o.getConcept().getUuid()))
			        .sorted(Comparator.comparing(Obs::getUuid)).collect(Collectors.toList());
			for (Obs obs : matches) {
				Type value = value(obs);
				if (value == null) {
					continue;
				}
				boolean retract = Boolean.TRUE.equals(obs.getVoided())
				        || (obs.getObsGroup() != null && Boolean.TRUE.equals(obs.getObsGroup().getVoided()));
				Observation observation = base(obs, encounter, systems, category, performers);
				observation.setValue(value);
				observation.setStatus(retract ? Observation.ObservationStatus.ENTEREDINERROR
				        : Observation.ObservationStatus.FINAL);
				result.add(observation);
			}
		}
		return result;
	}

	/** Configured members of a group, in configured order (voided ones included, for retraction). */
	static List<Obs> members(Obs group, List<String> fieldUuids) {
		Set<Obs> all = group.getGroupMembers(true);
		List<Obs> members = new ArrayList<>();
		if (all == null) {
			return members;
		}
		for (String uuid : fieldUuids) {
			all.stream().filter(o -> o.getConcept() != null && uuid.equals(o.getConcept().getUuid()))
			        .sorted(Comparator.comparing(Obs::getUuid)).forEach(members::add);
		}
		return members;
	}

	private Observation base(Obs obs, Encounter encounter, IdentifierSystems systems, CodeableConcept category,
	        List<Reference> performers) {
		Observation observation = new Observation();
		observation.setId(obs.getUuid());
		observation.addIdentifier().setSystem(systems.obsUuid()).setValue(obs.getUuid());
		observation.addCategory(category.copy());
		observation.setCode(conceptCodings.toCodeableConcept(obs.getConcept()));
		observation.setSubject(new Reference("Patient/" + encounter.getPatient().getUuid()));
		observation.setEncounter(new Reference("Encounter/" + encounter.getUuid()));
		if (obs.getObsDatetime() != null) {
			observation.setEffective(new DateTimeType(obs.getObsDatetime()));
		}
		performers.forEach(p -> observation.addPerformer(p.copy()));
		return observation;
	}

	/** The value by concept datatype: coded, text, date/datetime, numeric, boolean. Null if there is none. */
	Type value(Obs obs) {
		Concept concept = obs.getConcept();
		ConceptDatatype datatype = concept == null ? null : concept.getDatatype();
		if (obs.getValueCoded() != null) {
			return conceptCodings.toCodeableConcept(obs.getValueCoded());
		}
		if (StringUtils.isNotBlank(obs.getValueText())) {
			return new StringType(obs.getValueText().trim());
		}
		if (obs.getValueDatetime() != null) {
			// Observation.value[x] has no date type: a date concept becomes a dateTime with day precision
			DateTimeType dateTime = new DateTimeType(obs.getValueDatetime());
			if (datatype != null && datatype.isDate()) {
				dateTime.setPrecision(TemporalPrecisionEnum.DAY);
			}
			return dateTime;
		}
		if (obs.getValueBoolean() != null && datatype != null && datatype.isBoolean()) {
			return new BooleanType(obs.getValueBoolean());
		}
		if (obs.getValueNumeric() != null) {
			Quantity quantity = new Quantity().setValue(obs.getValueNumeric());
			if (concept instanceof ConceptNumeric && StringUtils.isNotBlank(((ConceptNumeric) concept).getUnits())) {
				quantity.setUnit(((ConceptNumeric) concept).getUnits());
			}
			return quantity;
		}
		return null;
	}

	/** Providers of the encounter, as Practitioner references (FHIR2 serves Practitioners by provider uuid). */
	static List<Reference> performers(Encounter encounter) {
		Collection<EncounterProvider> providers = encounter.getActiveEncounterProviders();
		if (providers == null) {
			return new ArrayList<>();
		}
		return providers.stream().map(EncounterProvider::getProvider).filter(Objects::nonNull)
		        .map(p -> p.getUuid()).distinct().sorted()
		        .map(uuid -> new Reference("Practitioner/" + uuid)).collect(Collectors.toList());
	}

	/** Bahmni form2 obs: form_namespace_and_path is "Bahmni^&lt;form name&gt;.&lt;version&gt;/&lt;field&gt;". */
	static boolean isFromForm(Obs obs, String formName) {
		String path = obs.getFormFieldPath();
		return path != null && path.startsWith(formName + ".");
	}
}
