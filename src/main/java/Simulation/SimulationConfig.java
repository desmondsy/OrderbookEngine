package Simulation;

import lombok.Getter;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

@Getter
public class SimulationConfig {
    private String matchingEngine;
    private int initIterations;
    private int iterations;
    private double tickSize;
    private double fairValueInit;
    private double fairValueDriftPerEvent;
    private double fairValueVolPerEvent;
    private double informedFlowFraction;
    private double makerHalfSpread;
    private double makerPlacementNoise;
    private double proRataFarTouchMinMultiplier; // pro rata order size has to be at least % of far touch
    private double proRataFarTouchMaxMultiplier;
    private boolean orderBookLoggingEnabled; // per-event BBO/volume logging on the orderbook hot path

    public SimulationConfig(String propertiesFilePath) {
        Properties properties = loadProperties(propertiesFilePath);
        setValuesFromProperties(properties); // TODO: handle null
        validateConfig();
    }

    private static Properties loadProperties(String filePath) {
        Properties properties = new Properties();
        try (InputStream input = SimulationConfig.class.getClassLoader().getResourceAsStream(filePath)) {
            if (input == null) {
                throw new IOException("Failed to load properties file: " + filePath);
            }
            properties.load(input);
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }

        return properties;
    }

    private void setValuesFromProperties(Properties properties) {
        this.matchingEngine = properties.getProperty("MATCHING_ENGINE");
        this.initIterations = Integer.parseInt(properties.getProperty("INIT_ITERATIONS"));
        this.iterations = Integer.parseInt(properties.getProperty("ITERATIONS"));
        this.tickSize = Double.parseDouble(properties.getProperty("TICK_SIZE"));
        this.fairValueInit = Double.parseDouble(properties.getProperty("FAIR_VALUE_INIT"));
        this.fairValueDriftPerEvent = Double.parseDouble(properties.getProperty("FAIR_VALUE_DRIFT_PER_EVENT"));
        this.fairValueVolPerEvent = Double.parseDouble(properties.getProperty("FAIR_VALUE_VOL_PER_EVENT"));
        this.informedFlowFraction = Double.parseDouble(properties.getProperty("INFORMED_FLOW_FRACTION"));
        this.makerHalfSpread = Double.parseDouble(properties.getProperty("MAKER_HALF_SPREAD"));
        this.makerPlacementNoise = Double.parseDouble(properties.getProperty("MAKER_PLACEMENT_NOISE"));
        this.proRataFarTouchMinMultiplier = Double.parseDouble(properties.getProperty("PRORATA_FAR_TOUCH_MIN_MULTIPLIER"));
        this.proRataFarTouchMaxMultiplier = Double.parseDouble(properties.getProperty("PRORATA_FAR_TOUCH_MAX_MULTIPLIER"));
        this.orderBookLoggingEnabled = Boolean.parseBoolean(
                properties.getProperty("ORDERBOOK_LOGGING_ENABLED", "true"));
    }

    private void validateConfig() {
        if (initIterations <= 0 || iterations <= 0 || tickSize <= 0 || fairValueInit <= 0) {
            throw new IllegalArgumentException("Invalid configuration values. Please check the properties file.");
        }

        if (fairValueVolPerEvent < 0 || makerHalfSpread <= 0 || makerPlacementNoise < 0) {
            throw new IllegalArgumentException("Invalid fair value / maker configuration values. Please check the properties file.");
        }

        if (informedFlowFraction < 0 || informedFlowFraction > 1) {
            throw new IllegalArgumentException("informedFlowFraction must be between 0 and 1.");
        }

        if (proRataFarTouchMinMultiplier > 1 || proRataFarTouchMinMultiplier <= 0)
        {
            throw new IllegalArgumentException("proRataFarTouchMinMultiplier must be between 0 and 1.");
        }

        if (proRataFarTouchMaxMultiplier > 1)
        {
            throw new IllegalArgumentException("proRataFarTouchMaxMultiplier must be less than 1.");
        }
    }
}
