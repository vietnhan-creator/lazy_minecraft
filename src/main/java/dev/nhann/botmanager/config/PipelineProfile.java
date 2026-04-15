package dev.nhann.botmanager.config;

import java.util.ArrayList;
import java.util.List;

public class PipelineProfile {
    private String id = "";
    private String name = "";
    private List<PipelineStepConfig> pipeline = new ArrayList<>();
    private List<PipelineConnectionConfig> pipelineConnections = new ArrayList<>();

    public PipelineProfile() {
    }

    public PipelineProfile(
        String id,
        String name,
        List<PipelineStepConfig> pipeline,
        List<PipelineConnectionConfig> pipelineConnections
    ) {
        this.id = id;
        this.name = name;
        setPipeline(pipeline);
        setPipelineConnections(pipelineConnections);
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<PipelineStepConfig> getPipeline() {
        return pipeline != null ? pipeline : new ArrayList<>();
    }

    public void setPipeline(List<PipelineStepConfig> pipeline) {
        this.pipeline = pipeline != null ? new ArrayList<>(pipeline) : new ArrayList<>();
    }

    public List<PipelineConnectionConfig> getPipelineConnections() {
        return pipelineConnections != null ? pipelineConnections : new ArrayList<>();
    }

    public void setPipelineConnections(List<PipelineConnectionConfig> pipelineConnections) {
        this.pipelineConnections = pipelineConnections != null ? new ArrayList<>(pipelineConnections) : new ArrayList<>();
    }
}
