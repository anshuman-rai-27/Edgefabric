package com.epam.edgefabric.cache_node_service.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WriteDecisionTest {

    @Test
    @DisplayName("toString should contain result, shouldPersist, and reason")
    void toString_ShouldReturnFormattedString() {
        WriteDecision decision = WriteDecision.created();

        String result = decision.toString();

        assertThat(result).isEqualTo("WriteDecision{result=CREATED, shouldPersist=true, reason='New entry created'}");
    }

    @Test
    @DisplayName("toString for idempotent decision should reflect false persist and custom reason")
    void toString_Idempotent_ShouldReturnCorrectValues() {
        WriteDecision decision = WriteDecision.idempotent("Same value");

        String result = decision.toString();

        assertThat(result).isEqualTo("WriteDecision{result=IDEMPOTENT, shouldPersist=false, reason='Same value'}");
    }
}

