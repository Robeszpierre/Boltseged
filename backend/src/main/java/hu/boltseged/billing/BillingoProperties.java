package hu.boltseged.billing;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "billingo")
public class BillingoProperties {
    private String apiBaseUrl = "https://api.billingo.hu/v3";
    private String apiKey = "";
    public String getApiBaseUrl() { return apiBaseUrl; }
    public void setApiBaseUrl(String apiBaseUrl) { this.apiBaseUrl = apiBaseUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public boolean hasApiKey() { return apiKey != null && !apiKey.isBlank(); }
}
