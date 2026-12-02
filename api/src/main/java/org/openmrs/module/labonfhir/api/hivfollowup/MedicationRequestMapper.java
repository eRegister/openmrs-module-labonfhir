package org.openmrs.module.labonfhir.api.hivfollowup;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.codehaus.jackson.JsonNode;
import org.codehaus.jackson.map.ObjectMapper;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Dosage;
import org.hl7.fhir.r4.model.Duration;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Medication;
import org.hl7.fhir.r4.model.MedicationRequest;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.SimpleQuantity;
import org.hl7.fhir.r4.model.Timing;
import org.openmrs.CareSetting;
import org.openmrs.Concept;
import org.openmrs.ConceptMap;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.Order;
import org.openmrs.module.fhir2.api.FhirMedicationService;
import org.openmrs.module.labonfhir.api.prescription.PrescriptionBundleBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Drug orders of the encounter (Medications tab) as MedicationRequests, mapped from the OpenMRS order itself, plus the
 * referenced Medication (from FHIR2, as the prescription push sends it).
 * <p>
 * Dosing: simple dosing (dose, dose units, frequency, route, PRN) goes to dosageInstruction.doseAndRate and timing.
 * Bahmni flexible dosing keeps a JSON object in dosing_instructions: "instructions" (administration instruction),
 * "additionalInstructions" (free text) and, for variable dosing, morningDose/afternoonDose/eveningDose, which become
 * one dosageInstruction per time of day. Free-text dosing goes to dosageInstruction.text.
 * <p>
 * Edits: a DISCONTINUE order is not a request of its own: the order it stops is re-sent with status stopped. A
 * REVISE order points to the order it replaces with priorPrescription, and that order is re-sent as stopped too.
 * priorPrescription is a logical reference (order-uuid identifier), so it never fails on an order not yet sent.
 */
@Component
public class MedicationRequestMapper {

	private static final Logger log = LoggerFactory.getLogger(MedicationRequestMapper.class);

	private static final ObjectMapper JSON = new ObjectMapper();

	static final String SYSTEM_CATEGORY = "http://terminology.hl7.org/CodeSystem/medicationrequest-category";

	static final String SYSTEM_TIMING_ABBREVIATION = "http://terminology.hl7.org/CodeSystem/v3-GTSAbbreviation";

	static final String UCUM = "http://unitsofmeasure.org";

	@Autowired
	private FhirMedicationService medicationService;

	@Autowired
	private ConceptCodings conceptCodings;

	@Autowired
	private HivFollowUpConfig config;

	public MedicationRequestMapper() {
	}

	MedicationRequestMapper(FhirMedicationService medicationService, ConceptCodings conceptCodings,
	    HivFollowUpConfig config) {
		this.medicationService = medicationService;
		this.conceptCodings = conceptCodings;
		this.config = config;
	}

	/** Non-voided drug orders of the encounter. */
	public static List<DrugOrder> drugOrders(Encounter encounter) {
		List<DrugOrder> orders = new ArrayList<>();
		for (Order proxy : encounter.getOrders()) {
			Order order = Orders.unproxy(proxy);
			if (order instanceof DrugOrder && !order.getVoided()) {
				orders.add((DrugOrder) order);
			}
		}
		orders.sort((a, b) -> a.getUuid().compareTo(b.getUuid()));
		return orders;
	}

	/** MedicationRequests (and Medications) for the drug orders of the encounter, keyed by Type/id. */
	public Map<String, org.hl7.fhir.r4.model.Resource> map(Encounter encounter) {
		IdentifierSystems systems = config.getIdentifierSystems();
		Map<String, org.hl7.fhir.r4.model.Resource> resources = new LinkedHashMap<>();
		for (DrugOrder order : drugOrders(encounter)) {
			if (order.getAction() != Order.Action.DISCONTINUE) {
				put(resources, toMedicationRequest(order, systems));
				addMedication(resources, order, systems);
			}
			Order previous = order.getPreviousOrder() == null ? null : Orders.unproxy(order.getPreviousOrder());
			if ((order.getAction() == Order.Action.DISCONTINUE || order.getAction() == Order.Action.REVISE)
			        && previous instanceof DrugOrder && !previous.getVoided()) {
				MedicationRequest stopped = toMedicationRequest((DrugOrder) previous, systems);
				stopped.setStatus(MedicationRequest.MedicationRequestStatus.STOPPED);
				if (order.getAction() == Order.Action.DISCONTINUE && order.getOrderReason() != null) {
					stopped.setStatusReason(conceptCodings.toCodeableConcept(order.getOrderReason()));
				}
				put(resources, stopped);
				addMedication(resources, (DrugOrder) previous, systems);
			}
		}
		return resources;
	}

	private static void put(Map<String, org.hl7.fhir.r4.model.Resource> resources, org.hl7.fhir.r4.model.Resource r) {
		resources.put(r.fhirType() + "/" + r.getIdElement().getIdPart(), r);
	}

	private void addMedication(Map<String, org.hl7.fhir.r4.model.Resource> resources, DrugOrder order,
	        IdentifierSystems systems) {
		if (order.getDrug() == null) {
			return;
		}
		Medication medication = medicationService.get(order.getDrug().getUuid());
		if (medication == null) {
			log.warn("FHIR2 returned no Medication for drug {}", order.getDrug().getUuid());
			return;
		}
		medication.setId(order.getDrug().getUuid());
		ConceptCodings.addConceptSystem(medication.getCode());
		ConceptCodings.addConceptSystem(medication.getForm());
		if (StringUtils.isNotBlank(order.getDrug().getName())) {
			medication.getCode().setText(order.getDrug().getName());
		}
		medication.setIdentifier(
		    Identifiers.replaced(medication.getIdentifier(), systems.medicationUuid(), order.getDrug().getUuid()));
		put(resources, medication);
	}

	MedicationRequest toMedicationRequest(DrugOrder order, IdentifierSystems systems) {
		MedicationRequest request = new MedicationRequest();
		request.setId(order.getUuid());
		request.addIdentifier().setSystem(systems.orderUuid()).setValue(order.getUuid());
		if (StringUtils.isNotBlank(order.getOrderNumber())) {
			request.addIdentifier().setSystem(systems.orderNumber()).setValue(order.getOrderNumber());
		}
		request.setStatus(status(order, new Date()));
		request.setIntent(MedicationRequest.MedicationRequestIntent.ORDER);
		if (order.getAction() != null) {
			request.addExtension().setUrl(systems.orderActionExtension())
			        .setValue(new org.hl7.fhir.r4.model.CodeType(order.getAction().name()));
		}
		CodeableConcept category = category(order.getCareSetting());
		if (category != null) {
			request.addCategory(category);
		}

		if (order.getDrug() != null) {
			request.setMedication(new Reference("Medication/" + order.getDrug().getUuid())
			        .setDisplay(order.getDrug().getName()));
		} else {
			CodeableConcept medication = conceptCodings.toCodeableConcept(order.getConcept());
			if (medication == null) {
				medication = new CodeableConcept();
			}
			if (StringUtils.isNotBlank(order.getDrugNonCoded())) {
				medication.setText(order.getDrugNonCoded().trim());
			}
			request.setMedication(medication);
		}

		request.setSubject(new Reference("Patient/" + order.getPatient().getUuid()));
		if (order.getEncounter() != null) {
			request.setEncounter(new Reference("Encounter/" + order.getEncounter().getUuid()));
		}
		if (order.getOrderer() != null) {
			request.setRequester(new Reference("Practitioner/" + order.getOrderer().getUuid()));
		}
		if (order.getDateActivated() != null) {
			request.setAuthoredOn(order.getDateActivated());
		}
		if (order.getPreviousOrder() != null) {
			request.setPriorPrescription(new Reference().setIdentifier(
			    new Identifier().setSystem(systems.orderUuid()).setValue(order.getPreviousOrder().getUuid())));
		}
		if (StringUtils.isNotBlank(order.getCommentToFulfiller())) {
			request.addNote().setText(order.getCommentToFulfiller().trim());
		}
		if (order.getOrderReason() != null && order.getAction() != Order.Action.DISCONTINUE) {
			request.addReasonCode(conceptCodings.toCodeableConcept(order.getOrderReason()));
		}

		request.setDosageInstruction(dosage(order));
		request.setDispenseRequest(dispenseRequest(order));
		return request;
	}

	/** active / stopped (discontinued or revised) / completed (expired) / cancelled (voided). */
	static MedicationRequest.MedicationRequestStatus status(Order order, Date now) {
		if (order.getVoided()) {
			return MedicationRequest.MedicationRequestStatus.CANCELLED;
		}
		if (order.getDateStopped() != null && !order.getDateStopped().after(now)) {
			return MedicationRequest.MedicationRequestStatus.STOPPED;
		}
		if (order.getAutoExpireDate() != null && !order.getAutoExpireDate().after(now)) {
			return MedicationRequest.MedicationRequestStatus.COMPLETED;
		}
		return MedicationRequest.MedicationRequestStatus.ACTIVE;
	}

	static CodeableConcept category(CareSetting careSetting) {
		if (careSetting == null || careSetting.getCareSettingType() == null) {
			return null;
		}
		String code = careSetting.getCareSettingType() == CareSetting.CareSettingType.INPATIENT ? "inpatient"
		        : "outpatient";
		return new CodeableConcept().addCoding(new Coding(SYSTEM_CATEGORY, code, StringUtils.capitalize(code)))
		        .setText(careSetting.getName());
	}

	// --- Dosage

	List<Dosage> dosage(DrugOrder order) {
		JsonNode json = parseJson(order.getDosingInstructions());
		PrescriptionBundleBuilder.DosageText text = PrescriptionBundleBuilder.dosageText(order);
		boolean freeText = isFreeText(order) && json == null;

		String administration = json == null ? null : textOrNull(json.get("instructions"));
		String additional = json == null ? null : textOrNull(json.get("additionalInstructions"));

		List<Dosage> dosages = new ArrayList<>();
		if (json != null && order.getDose() == null && hasVariableDose(json)) {
			// Bahmni variable dosing: one dosage per time of day
			addVariable(dosages, order, json.path("morningDose"), "MORN");
			addVariable(dosages, order, json.path("afternoonDose"), "AFT");
			addVariable(dosages, order, json.path("eveningDose"), "EVE");
		}
		if (dosages.isEmpty()) {
			Dosage dosage = new Dosage();
			if (!freeText) {
				dosage.setTiming(timing(order));
				if (order.getDose() != null) {
					dosage.addDoseAndRate().setDose(quantity(order.getDose(), order.getDoseUnits()));
				}
			}
			dosages.add(dosage);
		}

		int sequence = 1;
		for (Dosage dosage : dosages) {
			dosage.setSequence(sequence++);
			dosage.setText(freeText ? StringUtils.trimToNull(order.getDosingInstructions()) : text.text);
			if (order.getRoute() != null) {
				dosage.setRoute(conceptCodings.toCodeableConcept(order.getRoute()));
			}
			if (Boolean.TRUE.equals(order.getAsNeeded())) {
				if (StringUtils.isNotBlank(order.getAsNeededCondition())) {
					dosage.setAsNeeded(new CodeableConcept().setText(order.getAsNeededCondition().trim()));
				} else {
					dosage.setAsNeeded(new org.hl7.fhir.r4.model.BooleanType(true));
				}
			}
			if (administration != null) {
				dosage.addAdditionalInstruction(new CodeableConcept().setText(administration));
			}
			if (additional != null) {
				dosage.setPatientInstruction(additional);
			}
		}
		return dosages;
	}

	private void addVariable(List<Dosage> dosages, DrugOrder order, JsonNode dose, String when) {
		if (dose.isMissingNode() || dose.isNull() || dose.asDouble(0) <= 0) {
			return;
		}
		Dosage dosage = new Dosage();
		Timing timing = timing(order);
		timing.getRepeat().setFrequency(1).setPeriod(1).setPeriodUnit(Timing.UnitsOfTime.D);
		timing.getRepeat().addWhen(Timing.EventTiming.fromCode(when));
		dosage.setTiming(timing);
		dosage.addDoseAndRate().setDose(quantity(dose.asDouble(), order.getDoseUnits()));
		dosages.add(dosage);
	}

	/** Frequency concept as Timing.code, frequency per day as repeat, duration as boundsDuration. */
	Timing timing(DrugOrder order) {
		Timing timing = new Timing();
		if (order.getFrequency() != null) {
			if (order.getFrequency().getConcept() != null) {
				timing.setCode(conceptCodings.toCodeableConcept(order.getFrequency().getConcept()));
			}
			Double perDay = order.getFrequency().getFrequencyPerDay();
			if (perDay != null && perDay > 0) {
				Timing.TimingRepeatComponent repeat = timing.getRepeat();
				if (perDay >= 1 && perDay == Math.rint(perDay)) {
					repeat.setFrequency(perDay.intValue()).setPeriod(1).setPeriodUnit(Timing.UnitsOfTime.D);
				} else if (perDay < 1 && (1 / perDay) == Math.rint(1 / perDay)) {
					repeat.setFrequency(1).setPeriod(Math.rint(1 / perDay)).setPeriodUnit(Timing.UnitsOfTime.D);
				} else {
					// e.g. every 8 hours = 3/day handled above; anything else: per 24 h
					repeat.setFrequency(1).setPeriod(BigDecimal.valueOf(24 / perDay).setScale(2, BigDecimal.ROUND_HALF_UP))
					        .setPeriodUnit(Timing.UnitsOfTime.H);
				}
			}
		}
		Duration duration = duration(order);
		if (duration != null) {
			timing.getRepeat().setBounds(duration);
		}
		if (order.getEffectiveStartDate() != null && order.getUrgency() == Order.Urgency.ON_SCHEDULED_DATE) {
			timing.addEvent(order.getEffectiveStartDate());
		}
		return timing;
	}

	// --- Dispense

	MedicationRequest.MedicationRequestDispenseRequestComponent dispenseRequest(DrugOrder order) {
		MedicationRequest.MedicationRequestDispenseRequestComponent dispense = new MedicationRequest.MedicationRequestDispenseRequestComponent();
		if (order.getQuantity() != null) {
			Quantity q = quantity(order.getQuantity(), order.getQuantityUnits());
			SimpleQuantity quantity = new SimpleQuantity();
			q.copyValues(quantity);
			dispense.setQuantity(quantity);
		}
		if (order.getNumRefills() != null) {
			dispense.setNumberOfRepeatsAllowed(order.getNumRefills());
		}
		Duration duration = duration(order);
		if (duration != null) {
			dispense.setExpectedSupplyDuration(duration);
		}
		Date start = order.getEffectiveStartDate();
		Date end = order.getDateStopped() != null ? order.getDateStopped() : order.getAutoExpireDate();
		if (start != null || end != null) {
			dispense.setValidityPeriod(new Period().setStart(start).setEnd(end));
		}
		return dispense.isEmpty() ? null : dispense;
	}

	Quantity quantity(double value, Concept units) {
		Quantity quantity = new Quantity().setValue(value);
		if (units != null) {
			quantity.setUnit(PrescriptionBundleBuilder.conceptName(units));
			quantity.setSystem(org.openmrs.module.labonfhir.api.prescription.BonoloConcepts.SYSTEM_CONCEPT);
			quantity.setCode(units.getUuid());
		}
		return quantity;
	}

	/** OpenMRS duration (value + units concept) as a UCUM Duration; null if the units have no UCUM time code. */
	static Duration duration(DrugOrder order) {
		if (order.getDuration() == null) {
			return null;
		}
		String ucum = ucumTimeCode(order.getDurationUnits());
		if (ucum == null) {
			log.warn("Duration units of drug order {} are not a known time unit; duration not sent", order.getUuid());
			return null;
		}
		Duration duration = new Duration();
		duration.setValue(order.getDuration());
		duration.setSystem(UCUM);
		duration.setCode(ucum);
		duration.setUnit(PrescriptionBundleBuilder.conceptName(order.getDurationUnits()));
		return duration;
	}

	/** SNOMED CT duration codes (as OpenMRS maps them), then the English name. */
	static String ucumTimeCode(Concept units) {
		if (units == null) {
			return null;
		}
		for (ConceptMap map : units.getConceptMappings()) {
			if (map.getConceptReferenceTerm() == null) {
				continue;
			}
			switch (StringUtils.trimToEmpty(map.getConceptReferenceTerm().getCode())) {
				case "257997001":
					return "s";
				case "258701004":
					return "min";
				case "258702006":
					return "h";
				case "258703001":
					return "d";
				case "258705008":
					return "wk";
				case "258706009":
					return "mo";
				case "258707000":
					return "a";
				default:
			}
		}
		String name = StringUtils.lowerCase(PrescriptionBundleBuilder.conceptName(units), Locale.ENGLISH);
		if (name == null) {
			return null;
		}
		if (name.startsWith("second")) {
			return "s";
		}
		if (name.startsWith("minute")) {
			return "min";
		}
		if (name.startsWith("hour")) {
			return "h";
		}
		if (name.startsWith("day")) {
			return "d";
		}
		if (name.startsWith("week")) {
			return "wk";
		}
		if (name.startsWith("month")) {
			return "mo";
		}
		if (name.startsWith("year")) {
			return "a";
		}
		return null;
	}

	// --- JSON

	static boolean isFreeText(DrugOrder order) {
		return order.getDosingType() != null && order.getDosingType().getSimpleName().equals("FreeTextDosingInstructions");
	}

	static boolean hasVariableDose(JsonNode json) {
		return json.has("morningDose") || json.has("afternoonDose") || json.has("eveningDose");
	}

	static JsonNode parseJson(String value) {
		if (value == null || !value.trim().startsWith("{")) {
			return null;
		}
		try {
			return JSON.readTree(value);
		}
		catch (Exception e) {
			return null;
		}
	}

	private static String textOrNull(JsonNode node) {
		return node == null || node.isNull() || StringUtils.isBlank(node.asText()) ? null : node.asText().trim();
	}
}
