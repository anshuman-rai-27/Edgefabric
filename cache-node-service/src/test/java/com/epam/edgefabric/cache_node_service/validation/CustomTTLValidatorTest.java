package com.epam.edgefabric.cache_node_service.validation;

import com.epam.edgefabric.cache_node_service.exception.CustomTTLException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CustomTTLValidatorTest {

    // null TTL — should pass without throwing
    @Test
    void validateCustomTTL_shouldAcceptNull() {
        assertThatCode(() -> CustomTTLValidator.validateCustomTTL(null))
                .doesNotThrowAnyException();
    }

    // valid long string — should pass without throwing
    @Test
    void validateCustomTTL_shouldAcceptValidLongString() {
        assertThatCode(() -> CustomTTLValidator.validateCustomTTL("60000"))
                .doesNotThrowAnyException();
    }

    // zero is a valid long
    @Test
    void validateCustomTTL_shouldAcceptZero() {
        assertThatCode(() -> CustomTTLValidator.validateCustomTTL("0"))
                .doesNotThrowAnyException();
    }

    // negative value is a valid long
    @Test
    void validateCustomTTL_shouldAcceptNegativeLong() {
        assertThatCode(() -> CustomTTLValidator.validateCustomTTL("-1"))
                .doesNotThrowAnyException();
    }

    // Long.MAX_VALUE as string — valid
    @Test
    void validateCustomTTL_shouldAcceptMaxLong() {
        assertThatCode(() -> CustomTTLValidator.validateCustomTTL(String.valueOf(Long.MAX_VALUE)))
                .doesNotThrowAnyException();
    }

    // non-numeric string — must throw CustomTTLException
    @Test
    void validateCustomTTL_shouldThrowForNonNumericString() {
        assertThatThrownBy(() -> CustomTTLValidator.validateCustomTTL("not-a-number"))
                .isInstanceOf(CustomTTLException.class)
                .hasMessageContaining("milliseconds");
    }

    // decimal string — must throw because Long.parseLong does not accept decimals
    @Test
    void validateCustomTTL_shouldThrowForDecimalString() {
        assertThatThrownBy(() -> CustomTTLValidator.validateCustomTTL("60.5"))
                .isInstanceOf(CustomTTLException.class);
    }

    // empty string — must throw
    @Test
    void validateCustomTTL_shouldThrowForEmptyString() {
        assertThatThrownBy(() -> CustomTTLValidator.validateCustomTTL(""))
                .isInstanceOf(CustomTTLException.class);
    }

    // whitespace string — must throw
    @Test
    void validateCustomTTL_shouldThrowForWhitespaceString() {
        assertThatThrownBy(() -> CustomTTLValidator.validateCustomTTL("   "))
                .isInstanceOf(CustomTTLException.class);
    }
}
