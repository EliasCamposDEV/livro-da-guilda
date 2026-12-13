package com.eliascampos.usermanagement.auth;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class TotpServiceTest {

    private final TotpService totpService = new TotpService("Livro da Guilda");

    // Vetor do RFC 6238 (SHA1): segredo ASCII "12345678901234567890".
    private static final String RFC_SECRET =
            TotpService.base32Encode("12345678901234567890".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

    @Test
    void generatesSixDigitCodesMatchingRfc6238() {
        // Instante 59s -> contador 1. Valor de 6 digitos do RFC 6238 e 287082.
        assertThat(totpService.codeAt(RFC_SECRET, Instant.ofEpochSecond(59))).isEqualTo("287082");
        // Instante 1111111109s -> 081804 (6 digitos).
        assertThat(totpService.codeAt(RFC_SECRET, Instant.ofEpochSecond(1111111109L))).isEqualTo("081804");
    }

    @Test
    void verifyAcceptsCurrentStepAndOneStepDrift() {
        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        String code = totpService.codeAt(RFC_SECRET, now);

        assertThat(totpService.verify(RFC_SECRET, code, now)).isTrue();
        // Tolerancia de um passo (30s) para relogios levemente fora de sincronia.
        assertThat(totpService.verify(RFC_SECRET, code, now.plusSeconds(30))).isTrue();
        assertThat(totpService.verify(RFC_SECRET, code, now.plusSeconds(120))).isFalse();
    }

    @Test
    void verifyRejectsMalformedOrWrongCodes() {
        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        String wrong = totpService.codeAt(RFC_SECRET, now).equals("000000") ? "111111" : "000000";
        assertThat(totpService.verify(RFC_SECRET, null, now)).isFalse();
        assertThat(totpService.verify(RFC_SECRET, "12345", now)).isFalse();
        assertThat(totpService.verify(RFC_SECRET, "abcdef", now)).isFalse();
        assertThat(totpService.verify(RFC_SECRET, wrong, now)).isFalse();
    }

    @Test
    void base32RoundTrips() {
        byte[] raw = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
        byte[] decoded = TotpService.base32Decode(TotpService.base32Encode(raw));
        assertThat(decoded).isEqualTo(raw);
        // base32 de "foobar" conhecido: MZXW6YTBOI======
        assertThat(TotpService.base32Encode("foobar".getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                .isEqualTo("MZXW6YTBOI");
    }

    @Test
    void otpauthUriCarriesSecretAndIssuer() {
        String secret = totpService.generateSecret();
        String uri = totpService.otpauthUri("maria@email.com", secret);
        assertThat(uri).startsWith("otpauth://totp/");
        assertThat(uri).contains("secret=" + secret);
        assertThat(uri).contains("issuer=Livro%20da%20Guilda");
        assertThat(uri).contains("digits=6").contains("period=30");
    }
}
