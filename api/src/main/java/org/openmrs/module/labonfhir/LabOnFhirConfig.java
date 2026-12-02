package org.openmrs.module.labonfhir;

import static org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace;

import javax.net.ssl.SSLContext;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.util.Enumeration;

import org.apache.commons.lang.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.ssl.SSLContextBuilder;
import org.hl7.fhir.r4.model.Practitioner;
import org.openmrs.api.AdministrationService;
import org.openmrs.module.fhir2.api.FhirPractitionerService;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

@Component
@Configuration
public class LabOnFhirConfig implements ApplicationContextAware {

	public static final String GP_LIS_URL = "labonfhir.lisUrl";

	/** The lab system (LIS) that receives lab orders with their Task and returns results; empty = labonfhir.lisUrl. */
	public static final String GP_LAB_URL = "labonfhir.labUrl";

	public static final String GP_LAB_USER_NAME = "labonfhir.lab.userName";

	public static final String GP_LAB_PASSWORD = "labonfhir.lab.password";

	public static final String GP_LIS_USER_UUID = "labonfhir.lisUserUuid";

	public static final String GP_KEYSTORE_PATH = "labonfhir.keystorePath";

	public static final String GP_KEYSTORE_PASS = "labonfhir.keystorePass";

	public static final String GP_TRUSTSTORE_PATH = "labonfhir.truststorePath";

	public static final String GP_TRUSTSTORE_PASS = "labonfhir.truststorePass";

	public static final String GP_ACTIVATE_FHIR_PUSH = "labonfhir.activateFhirPush";

	private static final String TEMP_DEFAULT_LIS_URL = "https://testapi.openelisci.org:8444/hapi-fhir-jpaserver/fhir";

	public static final String GP_AUTH_TYPE = "labonfhir.authType";

	public static final String GP_USER_NAME = "labonfhir.userName";

	public static final String GP_PASSWORD = "labonfhir.password";

	public static final String GP_PATIENT_IDENTIFIER_UUID = "labonfhir.openmrsPatientIdentifier.uuid";

	public static final String GP_LIS_IDENTIFIER_SYSTEM_URL = "labonfhir.lisIdentifierSystem.url";

	public static final String GP_ORDER_TEST_UUIDS = "labonfhir.orderTestUuids";

	public static final String GP_LAB_UPDATE_TRIGGER_OBJECT = "labonfhir.labUpdateTriggerObject";

	public static final String GP_ADD_OBS_AS_TASK_INPUT = "labonfhir.addObsAsTaskInput";

	public static final String GP_FILTER_ORDER_BY_TEST_UUIDS = "labonfhir.filterOrderBytestUuids";

	public static final String GP_ACTIVATE_PRESCRIPTION_PUSH = "labonfhir.activatePrescriptionPush";

	/** DHIS2 org-unit code of the CDU Organization that owns fulfilment Tasks on the Bonolo server. */
	public static final String GP_CDU_ORGANIZATION = "labonfhir.bonolo.cduOrganization";

	public static final String DEFAULT_CDU_ORGANIZATION = "1-LESOTHO-CDU";

	/** eRegister pickup-site answer concept UUID = Collect &amp; Go pickup-point code, comma-separated. */
	public static final String GP_PICKUP_POINT_CODES = "labonfhir.bonolo.pickupPointCodes";

	/** Maseru Mall = 501, Mafeteng HOSP = 612: the two pickup points registered on the Bonolo server (2026-11-24). */
	public static final String DEFAULT_PICKUP_POINT_CODES = "e7bf3d40-3b35-464c-bac4-1f0d33401fb7=501,"
	        + "02d214e8-d89a-4870-9829-edf89e768518=612";

	public static final String GP_LAST_DISPENSE_FETCH = "labonfhir.prescription.lastDispenseFetch";

	public enum AuthType{
		SSL,
		BASIC
	}

	private static Log log = LogFactory.getLog(LabOnFhirConfig.class);

	private static ApplicationContext applicationContext;

	@Autowired
	@Qualifier("adminService")
	AdministrationService administrationService;

	@Autowired
	FhirPractitionerService practitionerService;

	public SSLConnectionSocketFactory sslConnectionSocketFactory() throws Exception {
		return new SSLConnectionSocketFactory(sslContext());
	}

	public SSLContext sslContext() throws Exception {
		SSLContextBuilder sslContextBuilder =  SSLContextBuilder.create();
		try {
			if(administrationService.getGlobalProperty(GP_KEYSTORE_PATH) != null && !administrationService.getGlobalProperty(GP_KEYSTORE_PATH).isEmpty()) {
				String keyPassword = administrationService.getGlobalProperty(GP_KEYSTORE_PASS);
				File truststoreFile = new File(administrationService.getGlobalProperty(GP_TRUSTSTORE_PATH));
				String truststorePassword = administrationService.getGlobalProperty(GP_TRUSTSTORE_PASS);

				KeyStore keystore = loadKeystore(administrationService.getGlobalProperty(GP_KEYSTORE_PATH));

				sslContextBuilder.loadKeyMaterial(keystore, keyPassword.toCharArray())
						.loadTrustMaterial(truststoreFile, truststorePassword.toCharArray());
			}
		} catch (Exception e) {
			log.error("ERROR creating SSL Context: " + e.toString() + getStackTrace(e));
		}

		return sslContextBuilder.build();
	}

	public String getLisUrl() {
		//return GP_OPENELIS_URL
		String url = administrationService.getGlobalProperty(GP_LIS_URL);

		if(StringUtils.isBlank(url)) {
			url = TEMP_DEFAULT_LIS_URL;
		}

		return url;
	}

	/** Where lab orders are sent and results fetched from: labonfhir.labUrl, or labonfhir.lisUrl when it is empty. */
	public String getLabUrl() {
		String url = administrationService.getGlobalProperty(GP_LAB_URL);
		return StringUtils.isBlank(url) ? getLisUrl() : url.trim();
	}

	/**
	 * Basic-auth user for the lab system. With labonfhir.labUrl set, only labonfhir.lab.userName is used, and blank
	 * means no authentication: the Bonolo credentials are never sent to a separate lab server. With labonfhir.labUrl
	 * empty, the lab system is labonfhir.lisUrl and labonfhir.userName is used, as before.
	 */
	public String getLabUserName() {
		return isSeparateLabServer() ? StringUtils.trimToNull(administrationService.getGlobalProperty(GP_LAB_USER_NAME))
		        : getLisUserName();
	}

	/** Basic-auth password for the lab system; see {@link #getLabUserName()}. */
	public String getLabPassword() {
		return isSeparateLabServer() ? administrationService.getGlobalProperty(GP_LAB_PASSWORD) : getLisPassword();
	}

	private boolean isSeparateLabServer() {
		return StringUtils.isNotBlank(administrationService.getGlobalProperty(GP_LAB_URL));
	}

	public String getCduOrganizationCode() {
		String code = administrationService.getGlobalProperty(GP_CDU_ORGANIZATION);
		return StringUtils.isBlank(code) ? DEFAULT_CDU_ORGANIZATION : code.trim();
	}

	/** Pickup-site answer concept UUID -> Collect &amp; Go pickup-point code. */
	public java.util.Map<String, String> getPickupPointCodes() {
		String value = administrationService.getGlobalProperty(GP_PICKUP_POINT_CODES);
		java.util.Map<String, String> codes = new java.util.LinkedHashMap<>();
		for (String pair : (StringUtils.isBlank(value) ? DEFAULT_PICKUP_POINT_CODES : value).split(",")) {
			String[] parts = pair.split("=", 2);
			if (parts.length == 2 && StringUtils.isNotBlank(parts[0]) && StringUtils.isNotBlank(parts[1])) {
				codes.put(parts[0].trim(), parts[1].trim());
			}
		}
		return codes;
	}

	public Boolean getActivateFhirPush() {
		String activatePush = administrationService.getGlobalProperty(GP_ACTIVATE_FHIR_PUSH, "true");
		return Boolean.valueOf(activatePush);
	}

	public String getLisUserUuid() {
		return administrationService.getGlobalProperty(GP_LIS_USER_UUID);
	}

	public String getLisUserName() {
		return administrationService.getGlobalProperty(GP_USER_NAME);
	}

	public String getLisPassword() {
		return administrationService.getGlobalProperty(GP_PASSWORD);
	}

	public String getPatientIdentifierUuid() {
		return administrationService.getGlobalProperty(GP_PATIENT_IDENTIFIER_UUID ,"05a29f94-c0ed-11e2-94be-8c13b969e334");
	}

	public String getLisIdentifierSystemUrl() {
		return administrationService.getGlobalProperty(GP_LIS_IDENTIFIER_SYSTEM_URL ,"http://openelis-global.org/pat_nationalId");
	}

	public String getOrderTestUuids() {
		return administrationService.getGlobalProperty(GP_ORDER_TEST_UUIDS, "160046AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA,165254AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
	}

	public String getLabUpdateTriggerObject() {
		return administrationService.getGlobalProperty(GP_LAB_UPDATE_TRIGGER_OBJECT, "Encounter");
	}

	public Boolean filterOrderByTestUuuids() {
		String filterOrders = administrationService.getGlobalProperty(GP_FILTER_ORDER_BY_TEST_UUIDS, "true");
		return Boolean.valueOf(filterOrders);
	}

	/** Bonolo prescriptions are sent only when this and labonfhir.activateFhirPush are both true. */
	public boolean isPrescriptionPushActive() {
		return Boolean.parseBoolean(administrationService.getGlobalProperty(GP_ACTIVATE_PRESCRIPTION_PUSH, "false"))
		        && Boolean.TRUE.equals(getActivateFhirPush());
	}

	public Boolean addObsAsTaskInput() {
		String addObsAsTaskInPut = administrationService.getGlobalProperty(GP_ADD_OBS_AS_TASK_INPUT, "false");
		return Boolean.valueOf(addObsAsTaskInPut);
	}


	public AuthType getAuthType() {
		String authTypeGp = administrationService.getGlobalProperty(GP_AUTH_TYPE);
		switch (authTypeGp.toUpperCase()) {
			case "BASIC":
				return AuthType.BASIC;
			case "SSL":
				return AuthType.SSL;
			default:
				return AuthType.BASIC;
		}
	}

	public boolean isLisEnabled() {
		return StringUtils.isNotBlank(getLisUrl());
	}

	public Practitioner getLisPractitioner() {
		return practitionerService.get(getLisUserUuid());
	}

	private KeyStore loadKeystore(String filePath) {
		InputStream is = null;
		KeyStore keystore = null;

		try {
			File file = new File(administrationService.getGlobalProperty(GP_KEYSTORE_PATH));
			is = new FileInputStream(file);
			keystore = KeyStore.getInstance(KeyStore.getDefaultType());

			String password = administrationService.getGlobalProperty(GP_KEYSTORE_PASS);

			keystore.load(is, password.toCharArray());

			Enumeration<String> enumeration = keystore.aliases();
			while(enumeration.hasMoreElements()) {
				String alias = enumeration.nextElement();
				log.info("alias name: " + alias);
				Certificate certificate = keystore.getCertificate(alias);
				log.info(certificate.toString());
			}

		} catch (java.security.cert.CertificateException e) {
			e.printStackTrace();
		} catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
		} catch (FileNotFoundException e) {
			e.printStackTrace();
		} catch (KeyStoreException e) {
			e.printStackTrace();
		} catch (IOException e) {
			e.printStackTrace();
		} finally {
			if(null != is)
				try {
					is.close();
				} catch (IOException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
		}

		return keystore;
	}

	@Override
	public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
		this.applicationContext = applicationContext;
	}
}
