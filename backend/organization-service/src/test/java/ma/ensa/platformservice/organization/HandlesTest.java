package ma.ensa.platformservice.organization;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit: the readable address of an organization (fit.tiko.ma). */
class HandlesTest {

    @Test
    void aNameBecomesAReadableAddress() {
        assertThat(Handles.suggest("Clinique Fès-Atlas")).isEqualTo("clinique-fes-atlas");
        assertThat(Handles.suggest("  FIT  ")).isEqualTo("fit");
        assertThat(Handles.suggest("Une organisation au nom vraiment très très long")).hasSizeLessThanOrEqualTo(30).doesNotEndWith("-");
    }

    @Test
    void nothingReadableOrReservedGivesNoSuggestion() {
        assertThat(Handles.suggest("é")).isNull();
        assertThat(Handles.suggest("@@")).isNull();
        assertThat(Handles.suggest("Admin")).isNull();
        assertThat(Handles.suggest("www")).isNull();
    }

    @Test
    void onlyDnsLabelsThatAreNotReservedAreValid() {
        assertThat(Handles.isValid("fit")).isTrue();
        assertThat(Handles.isValid("ma-clinique-2")).isTrue();
        assertThat(Handles.isValid("ab")).isFalse();
        assertThat(Handles.isValid("-fit")).isFalse();
        assertThat(Handles.isValid("fit-")).isFalse();
        assertThat(Handles.isValid("Fit")).isFalse();
        assertThat(Handles.isValid("fit.ma")).isFalse();
        assertThat(Handles.isValid("a--b")).isFalse();
        assertThat(Handles.isValid("api")).isFalse();
        // the technical address org-<uuid> stays the UUID's, never a chosen handle
        assertThat(Handles.isValid("org-" + UUID.randomUUID().toString().substring(0, 36 - 4))).isFalse();
    }

    @Test
    void theFallbackKeepsTheNameAndAddsTheStartOfTheId() {
        UUID id = UUID.fromString("3c3e1bab-14f5-4f4f-aa05-bb5618663665");
        assertThat(Handles.suffixed("fit", id)).isEqualTo("fit-3c3e1b");
        assertThat(Handles.suffixed(null, id)).isEqualTo("org-3c3e1bab");
        assertThat(Handles.isValid(Handles.suffixed("fit", id))).isTrue();
    }
}
