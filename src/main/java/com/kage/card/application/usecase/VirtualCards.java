package com.kage.card.application.usecase;

import com.kage.card.domain.entity.Card;
import com.kage.card.domain.entity.VirtualCard;
import com.kage.card.domain.enums.CardStatus;
import com.kage.card.domain.enums.VirtualCardKind;
import com.kage.card.domain.enums.VirtualCardStatus;
import com.kage.card.domain.repository.CardRepository;
import com.kage.card.domain.repository.SubscriptionPauseRepository;
import com.kage.card.domain.repository.VirtualCardMerchantRepository;
import com.kage.card.domain.repository.VirtualCardRepository;
import com.kage.card.domain.service.SubscriptionPolicy;
import com.kage.card.domain.service.CardNumberService;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Cartões virtuais de um cartão físico: criar (permanente ou temporário de 24h), ver os dados para
 * comprar online, bloquear/desbloquear e apagar. Compra com o número de um virtual usa o limite e a
 * fatura do físico ({@link #authorize}).
 *
 * Um virtual pode ser <b>exclusivo de um estabelecimento</b> ({@link #createForMerchant}, a partir de uma
 * assinatura): só aceita compras de lá — o número vazado não serve em outro lugar, e apagar o virtual
 * cancela a assinatura de vez (a próxima cobrança é recusada).
 */
public class VirtualCards {

    /** Virtuais vivos (nem apagados nem expirados) por cartão físico. */
    public static final int MAX_ACTIVE = 10;
    private static final int NUMBER_ATTEMPTS = 3;
    private static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("MM/yy");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record Input(UUID cardId, String nickname, String kind) {}

    /**
     * Sem o número completo: é o que aparece na lista.
     *
     * @param merchant    estabelecimento de que o virtual é exclusivo; nulo = compra em qualquer lugar
     * @param resumesOn a assinatura do exclusivo está pausada (o virtual bloqueado) e volta nesse dia; nulo = não está
     */
    public record Output(UUID virtualCardId, UUID cardId, String nickname, String kind, String maskedNumber,
                         String expiry, String status, LocalDateTime createdAt, LocalDateTime expiresAt,
                         LocalDateTime deletedAt, String merchant, LocalDate resumesOn) {}

    /** Os dados para preencher no site. Só para o dono do cartão e só de virtual que ainda vale. */
    public record Details(UUID virtualCardId, String nickname, String kind, String number, String cvv, String expiry,
                          String status, LocalDateTime expiresAt, String merchant) {}

    private final CardRepository cardRepository;
    private final VirtualCardRepository virtualCardRepository;
    private final CardNumberService numbers;
    private final VirtualCardMerchantRepository merchants;
    private final SubscriptionPauseRepository pauses;

    public VirtualCards(CardRepository cardRepository, VirtualCardRepository virtualCardRepository,
                        CardNumberService numbers) {
        this(cardRepository, virtualCardRepository, numbers, null);
    }

    public VirtualCards(CardRepository cardRepository, VirtualCardRepository virtualCardRepository,
                        CardNumberService numbers, VirtualCardMerchantRepository merchants) {
        this(cardRepository, virtualCardRepository, numbers, merchants, null);
    }

    /**
     * @param merchants os virtuais exclusivos de um estabelecimento
     * @param pauses    as pausas das assinaturas (o exclusivo bloqueado até um dia)
     */
    public VirtualCards(CardRepository cardRepository, VirtualCardRepository virtualCardRepository,
                        CardNumberService numbers, VirtualCardMerchantRepository merchants,
                        SubscriptionPauseRepository pauses) {
        this.merchants = merchants;
        this.pauses = pauses;
        this.cardRepository = cardRepository;
        this.virtualCardRepository = virtualCardRepository;
        this.numbers = numbers;
    }

    @Transactional
    public Details create(Input input) {
        VirtualCardKind kind = parseKind(input.kind());
        VirtualCard virtual = newVirtual(input.cardId(), input.nickname(), kind);
        return details(virtual, numbers.numberFor(virtual.id()), null);
    }

    /**
     * Virtual permanente exclusivo de um estabelecimento (o de uma assinatura): só aceita compras cuja
     * descrição dá a mesma chave ({@link SubscriptionPolicy#merchantKey}). Um vivo por estabelecimento.
     */
    @Transactional
    public Details createForMerchant(UUID cardId, String merchantKey, String merchantName) {
        if (merchants == null) throw new IllegalStateException("Virtuais por estabelecimento não configurados");
        LocalDateTime now = DomainTime.now();
        Map<UUID, VirtualCardMerchantRepository.Merchant> locked = merchants.findByCardId(cardId);
        boolean exists = virtualCardRepository.findByCardId(cardId).stream()
                .filter(v -> !v.isDeleted() && !v.isExpired(now))
                .anyMatch(v -> locked.containsKey(v.id()) && locked.get(v.id()).merchantKey().equals(merchantKey));
        if (exists) throw new BusinessRuleException("Já existe um cartão virtual exclusivo de " + merchantName);
        String nickname = merchantName.length() > VirtualCard.MAX_NICKNAME
                ? merchantName.substring(0, VirtualCard.MAX_NICKNAME).strip() : merchantName;
        VirtualCard virtual = newVirtual(cardId, nickname, VirtualCardKind.PERMANENT);
        VirtualCardMerchantRepository.Merchant merchant = new VirtualCardMerchantRepository.Merchant(merchantKey, merchantName);
        merchants.insert(virtual.id(), cardId, merchant, now);
        return details(virtual, numbers.numberFor(virtual.id()), merchantName);
    }

    /** O virtual vivo (nem apagado nem expirado) exclusivo desse estabelecimento, se houver. */
    public Optional<Output> forMerchant(UUID cardId, String merchantKey) {
        if (merchants == null) return Optional.empty();
        LocalDateTime now = DomainTime.now();
        Map<UUID, VirtualCardMerchantRepository.Merchant> locked = merchants.findByCardId(cardId);
        return virtualCardRepository.findByCardId(cardId).stream()
                .filter(v -> !v.isDeleted() && !v.isExpired(now))
                .filter(v -> locked.containsKey(v.id()) && locked.get(v.id()).merchantKey().equals(merchantKey))
                .findFirst()
                .map(v -> toOutput(v, now, locked.get(v.id()).merchantName(), resumesOn(v.id())));
    }

    private VirtualCard newVirtual(UUID cardId, String nickname, VirtualCardKind kind) {
        Card card = findCard(cardId);
        if (card.getStatus() != CardStatus.ACTIVE) {
            throw new BusinessRuleException("Cartão " + (card.getStatus() == CardStatus.BLOCKED ? "bloqueado" : "cancelado")
                    + ": não dá para criar cartão virtual");
        }
        LocalDateTime now = DomainTime.now();
        long alive = virtualCardRepository.findByCardId(card.getId()).stream()
                .filter(v -> !v.isDeleted() && !v.isExpired(now))
                .count();
        if (alive >= MAX_ACTIVE) {
            throw new BusinessRuleException("Limite de " + MAX_ACTIVE + " cartões virtuais: apague um para criar outro");
        }

        for (int attempt = 1; attempt <= NUMBER_ATTEMPTS; attempt++) {
            UUID id = UUID.randomUUID();
            String number = numbers.numberFor(id);
            VirtualCard virtual = VirtualCard.create(id, card.getId(), nickname, kind,
                    number.substring(number.length() - 4), numbers.hash(number));
            if (virtualCardRepository.insert(virtual)) return virtual;
            // 1 em 1 bilhão: outro virtual já tem este número; sorteia outro id
        }
        throw new IllegalStateException("Não foi possível gerar um número livre para o cartão virtual");
    }

    public List<Output> list(UUID cardId) {
        findCard(cardId);
        LocalDateTime now = DomainTime.now();
        Map<UUID, VirtualCardMerchantRepository.Merchant> locked = lockedOf(cardId);
        return virtualCardRepository.findByCardId(cardId).stream()
                .map(v -> toOutput(v, now, merchantName(locked, v.id()), resumesOn(v.id()))).toList();
    }

    public Details details(UUID cardId, UUID virtualCardId) {
        VirtualCard virtual = find(cardId, virtualCardId);
        if (virtual.isDeleted()) throw new BusinessRuleException("Cartão virtual foi apagado");
        if (virtual.isExpired(DomainTime.now())) throw new BusinessRuleException("Cartão virtual expirado");
        return details(virtual, numbers.numberFor(virtual.id()), merchantName(lockedOf(cardId), virtual.id()));
    }

    /** Novo nome para o virtual (o número não muda). */
    @Transactional
    public Output rename(UUID cardId, UUID virtualCardId, String nickname) {
        return save(find(cardId, virtualCardId).rename(nickname));
    }

    /**
     * A assinatura do virtual exclusivo foi renomeada: o virtual vivo dela acompanha — o nome (cortado em
     * {@value VirtualCard#MAX_NICKNAME} caracteres) e o estabelecimento mostrado. Sem virtual, nada.
     */
    public void renameForMerchant(UUID cardId, String merchantKey, String name) {
        Optional<Output> live = forMerchant(cardId, merchantKey);
        if (live.isEmpty()) return;
        UUID id = live.get().virtualCardId();
        String nickname = name.length() > VirtualCard.MAX_NICKNAME ? name.substring(0, VirtualCard.MAX_NICKNAME).strip() : name;
        virtualCardRepository.update(virtualCardRepository.findById(id).orElseThrow().rename(nickname));
        merchants.rename(id, name);
    }

    @Transactional
    public Output block(UUID cardId, UUID virtualCardId) {
        return save(find(cardId, virtualCardId).block());
    }

    /** Desbloquear na mão também acaba com a pausa da assinatura, se houver. */
    @Transactional
    public Output unblock(UUID cardId, UUID virtualCardId) {
        VirtualCard virtual = find(cardId, virtualCardId).unblock();
        closePause(virtual.id());
        return save(virtual);
    }

    @Transactional
    public Output delete(UUID cardId, UUID virtualCardId) {
        VirtualCard virtual = find(cardId, virtualCardId).delete();
        closePause(virtual.id());
        return save(virtual);
    }

    /**
     * Pausa a assinatura do virtual exclusivo vivo desse estabelecimento: ele fica bloqueado (as cobranças
     * são recusadas) até a véspera de {@code until}, quando {@link #endPause} o desbloqueia. Pausar de novo
     * troca a data. Se já estava bloqueado na mão, só passa a ter dia para voltar. Chamar numa transação.
     *
     * @return o virtual; vazio se o estabelecimento não tem virtual exclusivo vivo
     */
    public Optional<Output> pauseForMerchant(UUID cardId, String merchantKey, LocalDate until) {
        requirePauses();
        Optional<Output> live = forMerchant(cardId, merchantKey);
        if (live.isEmpty()) return Optional.empty();
        VirtualCard virtual = virtualCardRepository.findById(live.get().virtualCardId()).orElseThrow();
        Optional<SubscriptionPauseRepository.Pause> open = pauses.findOpen(virtual.id());
        if (open.isPresent()) {
            pauses.changeUntil(open.get().id(), until);
        } else {
            if (virtual.status() != VirtualCardStatus.BLOCKED) {
                virtual = virtual.block();
                virtualCardRepository.update(virtual);
            }
            pauses.insert(new SubscriptionPauseRepository.Pause(UUID.randomUUID(), cardId, merchantKey, virtual.id(),
                    DomainTime.today(), until, null), DomainTime.now());
        }
        return Optional.of(toOutput(virtual, DomainTime.now(), live.get().merchant(), until));
    }

    /**
     * Acaba a pausa hoje (o cliente desistiu dela ou chegou o dia): o virtual volta a aceitar as
     * cobranças. Chamar numa transação.
     *
     * @return o virtual desbloqueado; vazio se ele não estava pausado, ou se foi apagado ou expirou (aí só
     *         fecha a pausa)
     */
    public Optional<Output> endPause(UUID virtualCardId) {
        requirePauses();
        SubscriptionPauseRepository.Pause open = pauses.findOpen(virtualCardId).orElse(null);
        if (open == null) return Optional.empty();
        LocalDate today = DomainTime.today();
        pauses.end(open.id(), open.resumesOn().isBefore(today) ? open.resumesOn() : today);
        VirtualCard virtual = virtualCardRepository.findById(virtualCardId).orElseThrow();
        LocalDateTime now = DomainTime.now();
        if (virtual.isDeleted() || virtual.isExpired(now)) return Optional.empty();
        if (virtual.status() == VirtualCardStatus.BLOCKED) {
            virtual = virtual.unblock();
            virtualCardRepository.update(virtual);
        }
        return Optional.of(toOutput(virtual, now, merchantName(lockedOf(virtual.cardId()), virtual.id()), null));
    }

    /** As pausas em andamento que voltam até esse dia (o job diário as termina). */
    public List<SubscriptionPauseRepository.Pause> pausesEndingBy(LocalDate date) {
        return pauses == null ? List.of() : pauses.findOpenEndingBy(date);
    }

    /** O histórico de pausas do cartão (para a detecção de assinatura descontar os dias pausados). */
    public List<SubscriptionPauseRepository.Pause> pausesOf(UUID cardId) {
        return pauses == null ? List.of() : pauses.findByCardId(cardId);
    }

    /**
     * Um virtual exclusivo de estabelecimento, vivo ou não.
     *
     * @param deletedOn o dia em que foi apagado; nulo se não foi
     */
    public record MerchantCard(UUID virtualCardId, String merchantKey, LocalDate createdOn, LocalDate deletedOn) {}

    /** Todos os virtuais exclusivos que o cartão já teve (para a economia das assinaturas). */
    public List<MerchantCard> merchantCardsOf(UUID cardId) {
        if (merchants == null) return List.of();
        Map<UUID, VirtualCardMerchantRepository.Merchant> locked = merchants.findByCardId(cardId);
        return virtualCardRepository.findByCardId(cardId).stream()
                .filter(v -> locked.containsKey(v.id()))
                .map(v -> new MerchantCard(v.id(), locked.get(v.id()).merchantKey(), v.createdAt().toLocalDate(),
                        v.deletedAt() == null ? null : v.deletedAt().toLocalDate()))
                .toList();
    }

    private void closePause(UUID virtualCardId) {
        if (pauses == null) return;
        pauses.findOpen(virtualCardId).ifPresent(p -> pauses.end(p.id(), DomainTime.today()));
    }

    private LocalDate resumesOn(UUID virtualCardId) {
        return pauses == null ? null : pauses.findOpen(virtualCardId).map(SubscriptionPauseRepository.Pause::resumesOn)
                .orElse(null);
    }

    private void requirePauses() {
        if (pauses == null || merchants == null) throw new IllegalStateException("Pausa de assinatura não configurada");
    }

    /** Cartão físico cancelado: os virtuais morrem com ele. Chamar na transação do cancelamento. */
    public void deleteAllOf(UUID cardId) {
        virtualCardRepository.findByCardId(cardId).stream()
                .filter(v -> !v.isDeleted())
                .forEach(v -> virtualCardRepository.update(v.delete()));
    }

    /**
     * "Não reconheço" numa compra feita com o virtual: o número vazou, então ele é apagado.
     *
     * @return se apagou (false se já estava apagado)
     */
    public boolean deleteCompromised(UUID virtualCardId) {
        VirtualCard virtual = virtualCardRepository.findById(virtualCardId).orElse(null);
        if (virtual == null || virtual.isDeleted()) return false;
        virtualCardRepository.update(virtual.delete());
        return true;
    }

    /**
     * Compra chegou com o número de um virtual: ele precisa ser deste cartão e estar valendo e, se for
     * exclusivo de um estabelecimento, a compra tem de ser de lá ({@code description}, a descrição que a
     * bandeira mandou).
     *
     * @return o virtual (o id fica gravado na linha da fatura; o nome vai no aviso da compra)
     */
    public VirtualCard authorize(UUID cardId, String number, String description) {
        String digits = normalize(number);
        if (!digits.matches("\\d{16}")) throw new ValidationException("Número do cartão virtual deve ter 16 dígitos");
        VirtualCard virtual = virtualCardRepository.findByNumberHash(numbers.hash(digits))
                .filter(v -> v.cardId().equals(cardId))
                .orElseThrow(() -> new NotFoundException("Cartão virtual não encontrado"));
        if (pauses != null && virtual.status() == VirtualCardStatus.BLOCKED && merchants != null) {
            Optional<SubscriptionPauseRepository.Pause> open = pauses.findOpen(virtual.id());
            if (open.isPresent()) {
                String name = merchants.find(virtual.id()).map(VirtualCardMerchantRepository.Merchant::merchantName)
                        .orElse(virtual.nickname());
                throw new BusinessRuleException("Assinatura de " + name + " pausada: volta em "
                        + open.get().resumesOn().format(DAY));
            }
        }
        virtual.requireUsable(DomainTime.now());
        if (merchants != null) {
            merchants.find(virtual.id()).ifPresent(m -> {
                if (!m.merchantKey().equals(SubscriptionPolicy.merchantKey(description))) {
                    throw new BusinessRuleException("Cartão virtual exclusivo de " + m.merchantName());
                }
            });
        }
        return virtual;
    }

    /** Nome do virtual deste cartão com esse número (para o aviso de compra recusada), sem validar se ele vale. */
    public Optional<String> nicknameOf(UUID cardId, String number) {
        String digits = normalize(number);
        if (!digits.matches("\\d{16}")) return Optional.empty();
        return virtualCardRepository.findByNumberHash(numbers.hash(digits))
                .filter(v -> v.cardId().equals(cardId))
                .map(VirtualCard::nickname);
    }

    private static String normalize(String number) {
        return number == null ? "" : number.replaceAll("[\\s.-]", "");
    }

    private Output save(VirtualCard virtual) {
        virtualCardRepository.update(virtual);
        return toOutput(virtual, DomainTime.now(), merchantName(lockedOf(virtual.cardId()), virtual.id()),
                resumesOn(virtual.id()));
    }

    private Details details(VirtualCard v, String number, String merchant) {
        return new Details(v.id(), v.nickname(), v.kind().name(), number, numbers.cvvFor(number, v.expiry()),
                v.expiry().format(EXPIRY), v.displayStatus(DomainTime.now()), v.expiresAt(), merchant);
    }

    private static Output toOutput(VirtualCard v, LocalDateTime now, String merchant, LocalDate resumesOn) {
        return new Output(v.id(), v.cardId(), v.nickname(), v.kind().name(), "•••• " + v.lastDigits(),
                v.expiry().format(EXPIRY), v.displayStatus(now), v.createdAt(), v.expiresAt(), v.deletedAt(), merchant,
                resumesOn);
    }

    private Map<UUID, VirtualCardMerchantRepository.Merchant> lockedOf(UUID cardId) {
        return merchants == null ? Map.of() : merchants.findByCardId(cardId);
    }

    private static String merchantName(Map<UUID, VirtualCardMerchantRepository.Merchant> locked, UUID virtualCardId) {
        VirtualCardMerchantRepository.Merchant m = locked.get(virtualCardId);
        return m == null ? null : m.merchantName();
    }

    private static VirtualCardKind parseKind(String kind) {
        if (kind == null || kind.isBlank()) return VirtualCardKind.PERMANENT;
        try {
            return VirtualCardKind.valueOf(kind.strip().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Tipo inválido: use PERMANENT ou TEMPORARY");
        }
    }

    private VirtualCard find(UUID cardId, UUID virtualCardId) {
        findCard(cardId);
        return virtualCardRepository.findById(virtualCardId)
                .filter(v -> v.cardId().equals(cardId))
                .orElseThrow(() -> new NotFoundException("Cartão virtual não encontrado"));
    }

    private Card findCard(UUID cardId) {
        return cardRepository.findById(cardId).orElseThrow(() -> new NotFoundException("Cartão não encontrado"));
    }
}
