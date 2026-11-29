package com.kage.card.domain.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionPolicyTest {

    private static SubscriptionPolicy.Charge brl(String description, String amount, LocalDate date) {
        return new SubscriptionPolicy.Charge(UUID.randomUUID(), description, date.atTime(9, 0), "BRL",
                new BigDecimal(amount), new BigDecimal(amount));
    }

    private static SubscriptionPolicy.Charge usd(String description, String amount, String cost, LocalDate date) {
        return new SubscriptionPolicy.Charge(UUID.randomUUID(), description, date.atTime(9, 0), "USD",
                new BigDecimal(amount), new BigDecimal(cost));
    }

    private static LocalDate d(int month, int day) {
        return LocalDate.of(2035, month, day);
    }

    @Test
    void chaveDoEstabelecimento_semAcentoPontuacaoNumerosEDominio() {
        assertThat(SubscriptionPolicy.merchantKey("Netflix.com")).isEqualTo("NETFLIX");
        assertThat(SubscriptionPolicy.merchantKey("NETFLIX 0123")).isEqualTo("NETFLIX");
        assertThat(SubscriptionPolicy.merchantKey("www.netflix.com.br")).isEqualTo("NETFLIX");
        assertThat(SubscriptionPolicy.merchantKey("PAYPAL *Spotify")).isEqualTo("PAYPAL SPOTIFY");
        assertThat(SubscriptionPolicy.merchantKey("Clube do Café")).isEqualTo("CLUBE DO CAFE");
        assertThat(SubscriptionPolicy.merchantKey("Smart Fit 2")).isEqualTo("SMART FIT");
        assertThat(SubscriptionPolicy.merchantKey("123 *** 456")).isNull();
        assertThat(SubscriptionPolicy.merchantKey(null)).isNull();
    }

    @Test
    void mesmoValorTodoMes_eAssinatura_comAProximaCobranca() {
        var detected = SubscriptionPolicy.detect(List.of(
                brl("Netflix.com", "39.90", d(1, 31)),
                brl("NETFLIX.COM", "39.90", d(2, 28)), // 28 dias: o mês curto cabe
                brl("Netflix.com", "39.90", d(3, 31))));
        assertThat(detected).singleElement().satisfies(s -> {
            assertThat(s.key()).isEqualTo("NETFLIX");
            assertThat(s.charges()).hasSize(3);
            assertThat(s.name()).isEqualTo("Netflix.com");
            assertThat(s.latestChange()).isEmpty();
            assertThat(s.lastPriceChange()).isEmpty();
            assertThat(s.nextChargeDate()).isEqualTo(d(4, 30));
            assertThat(s.activeOn(d(5, 10))).isTrue(); // 40 dias depois da última
            assertThat(s.activeOn(d(5, 11))).isFalse();
        });
    }

    @Test
    void nome_eODaPrimeiraCobranca_mesmoComODescritorMudando() {
        var s = SubscriptionPolicy.detect(List.of(
                brl("Netflix", "39.90", d(1, 15)),
                brl("NETFLIX.COM", "39.90", d(2, 15)),
                brl("netflix.com 0099", "39.90", d(3, 15)))).get(0);
        assertThat(s.name()).isEqualTo("Netflix");
        assertThat(s.last().description()).isEqualTo("netflix.com 0099");
    }

    @Test
    void reajuste_continuaAssinatura_eDizAMudanca() {
        var s = SubscriptionPolicy.detect(List.of(
                brl("Spotify", "21.90", d(1, 5)),
                brl("Spotify", "21.90", d(2, 5)),
                brl("Spotify", "23.90", d(3, 5)))).get(0);
        assertThat(s.latestChange()).hasValueSatisfying(c -> {
            assertThat(c.from()).isEqualByComparingTo("21.90");
            assertThat(c.to()).isEqualByComparingTo("23.90");
            assertThat(c.percent()).isEqualByComparingTo("9.1");
            assertThat(c.at()).isEqualTo(d(3, 5));
        });

        // um mês depois, mesmo valor: a última mudança continua sendo a de março
        var later = SubscriptionPolicy.detect(List.of(
                brl("Spotify", "21.90", d(1, 5)), brl("Spotify", "21.90", d(2, 5)),
                brl("Spotify", "23.90", d(3, 5)), brl("Spotify", "23.90", d(4, 5)))).get(0);
        assertThat(later.latestChange()).isEmpty();
        assertThat(later.lastPriceChange()).hasValueSatisfying(c -> assertThat(c.at()).isEqualTo(d(3, 5)));
    }

    @Test
    void valorSempreDiferente_naoEAssinatura() {
        // o mercado do mês: todo mês, nunca o mesmo valor
        assertThat(SubscriptionPolicy.detect(List.of(
                brl("Mercado Bom Preço", "412.30", d(1, 10)),
                brl("Mercado Bom Preço", "388.15", d(2, 9)),
                brl("Mercado Bom Preço", "455.00", d(3, 11))))).isEmpty();
    }

    @Test
    void foraDoRitmoMensal_naoEAssinatura() {
        // semanal (7 dias) e bimestral (60 dias)
        assertThat(SubscriptionPolicy.detect(List.of(brl("Padaria", "15.00", d(1, 1)), brl("Padaria", "15.00", d(1, 8)))))
                .isEmpty();
        assertThat(SubscriptionPolicy.detect(List.of(brl("Revista", "30.00", d(1, 1)), brl("Revista", "30.00", d(3, 2)))))
                .isEmpty();
        // uma cobrança só
        assertThat(SubscriptionPolicy.detect(List.of(brl("Netflix", "39.90", d(1, 1))))).isEmpty();
    }

    @Test
    void lacunaQuebraASequencia_valeAMaisRecente() {
        // jan e fev seguidas, depois 3 meses sem nada e volta em junho: a sequência nova tem 1 só
        assertThat(SubscriptionPolicy.detect(List.of(brl("Academia", "99.90", d(1, 10)),
                brl("Academia", "99.90", d(2, 10)), brl("Academia", "99.90", d(6, 10))))).isEmpty();
        // voltou e cobrou de novo em julho: assinatura com as duas mais recentes
        var s = SubscriptionPolicy.detect(List.of(brl("Academia", "99.90", d(1, 10)),
                brl("Academia", "99.90", d(2, 10)), brl("Academia", "99.90", d(6, 10)),
                brl("Academia", "99.90", d(7, 10)))).get(0);
        assertThat(s.charges()).extracting(c -> c.chargedAt().toLocalDate()).containsExactly(d(6, 10), d(7, 10));
    }

    @Test
    void emMoedaEstrangeira_comparaNaMoeda_naoNoReal() {
        // USD 15,49 todo mês, o real variando: não é mudança de valor
        var s = SubscriptionPolicy.detect(List.of(
                usd("ChatBot Plus", "15.49", "92.61", d(1, 3)),
                usd("ChatBot Plus", "15.49", "95.20", d(2, 3)))).get(0);
        assertThat(s.latestChange()).isEmpty();
        assertThat(s.last().cost()).isEqualByComparingTo("95.20");

        var raised = SubscriptionPolicy.detect(List.of(
                usd("ChatBot Plus", "15.49", "92.61", d(1, 3)), usd("ChatBot Plus", "15.49", "95.20", d(2, 3)),
                usd("ChatBot Plus", "19.99", "120.00", d(3, 3)))).get(0);
        assertThat(raised.latestChange()).hasValueSatisfying(c -> {
            assertThat(c.currency()).isEqualTo("USD");
            assertThat(c.percent()).isEqualByComparingTo("29.1");
        });
    }

    @Test
    void desconto_percentualNegativo_eEstabelecimentosSeparados() {
        var detected = SubscriptionPolicy.detect(List.of(
                brl("Disney Plus", "43.90", d(1, 20)), brl("Disney Plus", "43.90", d(2, 20)),
                brl("Disney Plus", "33.90", d(3, 20)),
                brl("Globoplay", "24.90", d(2, 1)), brl("Globoplay", "24.90", d(3, 1))));
        assertThat(detected).extracting(SubscriptionPolicy.Detected::key).containsExactly("DISNEY PLUS", "GLOBOPLAY");
        assertThat(detected.get(0).latestChange()).hasValueSatisfying(c ->
                assertThat(c.percent()).isEqualByComparingTo("-22.8"));
    }

    @Test
    void mesPausado_naoQuebraASequencia_eAProximaPulaAPausa() {
        var charges = List.of(brl("Netflix", "39.90", d(1, 15)), brl("Netflix", "39.90", d(2, 15)),
                brl("Netflix", "39.90", d(4, 15)));
        // sem a pausa, os 59 dias quebram a sequência e abril sozinho não é assinatura
        assertThat(SubscriptionPolicy.detect(charges)).isEmpty();
        var paused = Map.of("NETFLIX", List.of(new SubscriptionPolicy.Paused(d(2, 20), d(4, 10))));
        assertThat(SubscriptionPolicy.detect(charges, paused)).singleElement().satisfies(s -> {
            assertThat(s.charges()).hasSize(3);
            assertThat(s.nextChargeDate()).isEqualTo(d(5, 15));
            assertThat(s.pausedBetween(d(2, 15), d(4, 16))).isTrue();
            assertThat(s.pausedBetween(d(4, 15), d(5, 16))).isFalse();
        });
    }

    @Test
    void pausaEmAndamento_naoPareceCancelada_eAProximaVemDepoisDela() {
        var paused = Map.of("NETFLIX", List.of(new SubscriptionPolicy.Paused(d(2, 20), d(5, 1))));
        var s = SubscriptionPolicy.detect(List.of(brl("Netflix", "39.90", d(1, 15)), brl("Netflix", "39.90", d(2, 15))),
                paused).get(0);
        assertThat(s.nextChargeDate()).isEqualTo(d(5, 15)); // 15/03 e 15/04 caem na pausa
        assertThat(s.pausedOn(d(4, 30))).isTrue();
        assertThat(s.pausedOn(d(5, 1))).isFalse(); // volta nesse dia
        assertThat(s.activeOn(d(4, 30))).isTrue();
        // os 40 dias contam sem os 70 pausados: 15/02 + 110 = 05/06
        assertThat(s.activeOn(d(6, 5))).isTrue();
        assertThat(s.activeOn(d(6, 6))).isFalse();
    }
}
