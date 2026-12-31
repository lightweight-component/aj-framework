package com.ajaxjs.framework.spring.statistics;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class Statistics {
    private String beanName;

    private long beforeInstantiation;

    private long afterInstantiation;

    private long beforeInitialization;

    private long afterInitialization;

    /**
     * calculateInstantiationCostTime + calculateInitializationCostTime
     *
     * @return The total cost time
     */
    public long calculateTotalCostTime() {
        // calculateInstantiationCostTime+calculateInitializationCostTime
        return (afterInstantiation - beforeInstantiation) + (afterInitialization - beforeInitialization);
    }

    public String toConsoleString() {
        long l = calculateTotalCostTime();

        return "\t" + getBeanName() + "\t" + (l < 0 || l > 10000000 ? "N/A" : l + "ms") + "\t\n";
    }
}
