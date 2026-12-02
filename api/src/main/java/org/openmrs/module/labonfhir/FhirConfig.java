package org.openmrs.module.labonfhir;

import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.openmrs.module.labonfhir.LabOnFhirConfig.AuthType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.apache.ApacheRestfulClientFactory;
import ca.uhn.fhir.rest.client.api.IRestfulClientFactory;
import ca.uhn.fhir.rest.client.interceptor.BasicAuthInterceptor;
import ca.uhn.fhir.rest.client.api.IGenericClient;

@Configuration("labOrderFhirConfig")
public class FhirConfig {
    
    @Autowired
    private LabOnFhirConfig config;
    
    /** FHIR2's context: the lab client keeps using it, so lab bundles are encoded exactly as before. */
    @Autowired
    @Qualifier("fhirR4")
    private FhirContext fhir2Context;
    
    /**
     * The client's own context, not FHIR2's shared "fhirR4" bean: FHIR2's context has a narrative generator, which
     * fills every resource we send with an HTML narrative linking to the OpenMRS host (localhost:8080/openmrs/ws/fhir2).
     * A context without one sends resources as built, and leaves FHIR2's own REST API unchanged.
     */
    private final FhirContext fhirContext = newClientContext();
    
    static FhirContext newClientContext() {
        FhirContext context = FhirContext.forR4();
        context.setNarrativeGenerator(null);
        return context;
    }
    
    private static void configureFhirHttpClient(FhirContext context, CloseableHttpClient httpClient) {
        IRestfulClientFactory clientFactory = new ApacheRestfulClientFactory(context);
        clientFactory.setHttpClient(httpClient);
        context.setRestfulClientFactory(clientFactory);
    }
    
    /**
     * The Bonolo Health FHIR server at labonfhir.lisUrl: prescriptions, dispenses and HIV follow-up bundles. (The
     * name is historical: lab orders use {@link #getLabFhirClient()}.)
     */
    @Bean(name ="labOrderFhirClient")
    public IGenericClient getFhirClient() throws Exception {
        if (config.getAuthType().equals(AuthType.SSL)) {
            CloseableHttpClient client = HttpClientBuilder.create().setSSLSocketFactory(config.sslConnectionSocketFactory()).build();
            configureFhirHttpClient(fhirContext, client);
        }

        IGenericClient fhirClient = fhirContext.newRestfulGenericClient(config.getLisUrl());
        if (config.getAuthType().equals(AuthType.BASIC)) {
            BasicAuthInterceptor authInterceptor = new BasicAuthInterceptor(config.getLisUserName(),
                    config.getLisPassword());
            fhirClient.registerInterceptor(authInterceptor);
        }
        return fhirClient;
    }
    
    /**
     * The lab system at labonfhir.labUrl (labonfhir.lisUrl when empty): lab orders with their Task, as before the
     * Bonolo pushes, and the results fetched back from completed Tasks. Same context, auth and SSL handling as the
     * original lab client.
     */
    @Bean(name = "labFhirClient")
    public IGenericClient getLabFhirClient() throws Exception {
        if (config.getAuthType().equals(AuthType.SSL)) {
            CloseableHttpClient client = HttpClientBuilder.create().setSSLSocketFactory(config.sslConnectionSocketFactory()).build();
            configureFhirHttpClient(fhir2Context, client);
        }

        IGenericClient fhirClient = fhir2Context.newRestfulGenericClient(config.getLabUrl());
        // no user name: a lab server without authentication (never falls back to the Bonolo credentials)
        if (config.getAuthType().equals(AuthType.BASIC) && config.getLabUserName() != null) {
            fhirClient.registerInterceptor(new BasicAuthInterceptor(config.getLabUserName(), config.getLabPassword()));
        }
        return fhirClient;
    }
    
}
