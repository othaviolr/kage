package com.kage.card.application.usecase;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CardSubscriptionsCapSuggestionTest {

    private static CardSubscriptions.Item item(String name, String cost, LocalDate first, String virtualStatus) {
        BigDecimal value = new BigDecimal(cost);
        VirtualCards.Output virtual = virtualStatus == null ? null : new VirtualCards.Output(UUID.randomUUID(),
                UUID.randomUUID(), name, "PERMANENT", "**** 1234", "12/30", virtualStatus, null, null, null, name, null);
        return new CardSubscriptions.Item(UUID.nameUUIDFromBytes(name.getBytes()), name, name, false, "BRL", value, value,
                value.multiply(BigDecimal.valueOf(12)), "ACTIVE", first, first.plusMonths(1), first.plusMonths(2), null, false,
                List.of(), virtual, null);
    }

    private static final LocalDate JAN = LocalDate.of(2035, 1, 10);

    @Test
    void aMaisBarataQueBasta() {
        List<CardSubscriptions.Item> items = List.of(item("Netflix", "49.90", JAN, null), item("Spotify", "21.90", JAN, null),
                item("Clube", "30.00", JAN, "ACTIVE"));
        // 101,80 com teto de 100: passa 1,80 — o Spotify basta e é o mais barato
        CardSubscriptions.Suggestion s = CardSubscriptions.suggest(items, new BigDecimal("100"), new BigDecimal("101.80"));
        assertThat(s.name()).isEqualTo("Spotify");
        assertThat(s.totalAfter()).isEqualByComparingTo("79.90");
        assertThat(s.withinCap()).isTrue();
        assertThat(s.canPause()).isFalse();
        // passa 25: o Spotify não basta, o Clube (com virtual ativo) sim
        s = CardSubscriptions.suggest(items, new BigDecimal("76.80"), new BigDecimal("101.80"));
        assertThat(s.name()).isEqualTo("Clube");
        assertThat(s.withinCap()).isTrue();
        assertThat(s.canPause()).isTrue();
    }

    @Test
    void nenhumaBasta_aMaisCara() {
        List<CardSubscriptions.Item> items = List.of(item("Netflix", "49.90", JAN, null), item("Spotify", "21.90", JAN, null));
        CardSubscriptions.Suggestion s = CardSubscriptions.suggest(items, new BigDecimal("10"), new BigDecimal("71.80"));
        assertThat(s.name()).isEqualTo("Netflix");
        assertThat(s.totalAfter()).isEqualByComparingTo("21.90");
        assertThat(s.withinCap()).isFalse();
    }

    @Test
    void empate_aMaisAntiga_eVirtualBloqueadoNaoPausa() {
        List<CardSubscriptions.Item> items = List.of(item("B", "20.00", JAN, "BLOCKED"), item("A", "20.00", JAN.plusMonths(3), null));
        CardSubscriptions.Suggestion s = CardSubscriptions.suggest(items, new BigDecimal("30"), new BigDecimal("40"));
        assertThat(s.name()).isEqualTo("B");
        assertThat(s.canPause()).isFalse();
        assertThat(CardSubscriptions.suggest(List.of(), BigDecimal.ONE, BigDecimal.TEN)).isNull();
    }

    @Test
    void dentroDoTeto_semSugestao() {
        List<CardSubscriptions.Item> items = List.of(item("Netflix", "49.90", JAN, null));
        assertThat(CardSubscriptions.capOf(new BigDecimal("100"), new BigDecimal("49.90"), items).suggestion()).isNull();
        assertThat(CardSubscriptions.capOf(new BigDecimal("40"), new BigDecimal("49.90"), items).suggestion().name())
                .isEqualTo("Netflix");
    }
}
