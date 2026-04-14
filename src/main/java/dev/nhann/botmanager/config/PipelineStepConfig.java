package dev.nhann.botmanager.config;

import java.util.LinkedHashMap;
import java.util.Map;

public class PipelineStepConfig {
    private String type = "";
    private Map<String, Object> data = new LinkedHashMap<>();

    public PipelineStepConfig() {
    }

    public PipelineStepConfig(String type, Map<String, Object> data) {
        this.type = type;
        this.data = new LinkedHashMap<>(data);
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public Map<String, Object> getData() {
        return data;
    }

    public void setData(Map<String, Object> data) {
        this.data = new LinkedHashMap<>(data);
    }
}

