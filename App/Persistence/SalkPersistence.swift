import Foundation
import SalkCore
import SwiftData

/// Local-only SwiftData persistence model representing a Salk chat conversation.
/// Stored exclusively on-device with zero iCloud synchronization.
@Model
public final class ConversationEntity {
    @Attribute(.unique) public var id: UUID
    public var title: String
    public var createdAt: Date
    public var updatedAt: Date
    public var modelId: String
    public var systemPrompt: String
    public var estimatedTokens: Int

    // What the model still knows when the chat no longer fits. The messages below are never deleted.
    public var memorySummary: String?
    public var memoryStartID: UUID?
    public var compactionCount: Int = 0

    // Optional local chat organization (project folder + Solar color/icon tags).
    public var projectName: String?
    public var tagColorRaw: String?
    public var tagIconRaw: String?

    @Relationship(deleteRule: .cascade, inverse: \ChatMessageEntity.conversation)
    public var messages: [ChatMessageEntity]

    public init(
        id: UUID = UUID(),
        title: String = "New Chat",
        createdAt: Date = Date(),
        updatedAt: Date = Date(),
        modelId: String = ModelCatalog.defaultChatModel.id,
        systemPrompt: String = AppPreferences.defaultSystemPrompt,
        estimatedTokens: Int = 0,
        projectName: String? = nil,
        tagColorRaw: String? = nil,
        tagIconRaw: String? = nil,
        messages: [ChatMessageEntity] = []
    ) {
        self.id = id
        self.title = title
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.modelId = modelId
        self.systemPrompt = systemPrompt
        self.estimatedTokens = estimatedTokens
        self.projectName = projectName
        self.tagColorRaw = tagColorRaw
        self.tagIconRaw = tagIconRaw
        self.messages = messages
    }

    public var tagColor: ChatTagColor {
        tagColorRaw.flatMap(ChatTagColor.init(rawValue:)) ?? .none
    }

    public var tagIcon: ChatTagIcon {
        tagIconRaw.flatMap(ChatTagIcon.init(rawValue:)) ?? .none
    }

    public var memory: ConversationMemory {
        get {
            ConversationMemory(
                summary: memorySummary,
                firstRememberedID: memoryStartID,
                compactionCount: compactionCount
            )
        }
        set {
            memorySummary = newValue.summary
            memoryStartID = newValue.firstRememberedID
            compactionCount = newValue.compactionCount
        }
    }

    /// Messages sorted deterministically in chronological order.
    public var sortedMessages: [ChatMessageEntity] {
        messages.sorted { lhs, rhs in
            if lhs.orderIndex != rhs.orderIndex {
                return lhs.orderIndex < rhs.orderIndex
            }
            if lhs.createdAt != rhs.createdAt {
                return lhs.createdAt < rhs.createdAt
            }
            return lhs.id.uuidString < rhs.id.uuidString
        }
    }

    /// Preview snippet of the most recent non-empty message for the sidebar.
    public var lastMessagePreview: String {
        guard let last = sortedMessages.last(where: {
            !$0.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }) else {
            return "No messages yet"
        }
        return last.content
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public func toSummary() -> ConversationSummary {
        ConversationSummary(
            id: id,
            title: title,
            preview: lastMessagePreview,
            createdAt: createdAt,
            updatedAt: updatedAt,
            messageCount: messages.count,
            modelID: modelId,
            projectName: projectName,
            tagColor: tagColor,
            tagIcon: tagIcon
        )
    }
}

/// Local-only SwiftData persistence model representing an individual chat message turn.
@Model
public final class ChatMessageEntity {
    @Attribute(.unique) public var id: UUID
    /// Raw role identifier: `"system"`, `"user"`, or `"assistant"`.
    public var roleRaw: String
    public var content: String
    public var thinkingText: String?
    public var thinkingSeconds: Double?
    public var createdAt: Date
    public var orderIndex: Int
    public var tokensPerSecond: Double?
    public var promptTokens: Int?
    public var completionTokens: Int?
    public var cachedTokens: Int?
    public var backendDevice: String?
    public var activeKVFormat: String?
    public var isVoiceOrigin: Bool
    public var modelId: String?
    public var isError: Bool

    public var conversation: ConversationEntity?

    public init(
        id: UUID = UUID(),
        roleRaw: String,
        content: String,
        thinkingText: String? = nil,
        thinkingSeconds: Double? = nil,
        createdAt: Date = Date(),
        orderIndex: Int = 0,
        tokensPerSecond: Double? = nil,
        promptTokens: Int? = nil,
        completionTokens: Int? = nil,
        cachedTokens: Int? = nil,
        backendDevice: String? = nil,
        activeKVFormat: String? = nil,
        isVoiceOrigin: Bool = false,
        modelId: String? = nil,
        isError: Bool = false,
        conversation: ConversationEntity? = nil
    ) {
        self.id = id
        self.roleRaw = roleRaw
        self.content = content
        self.thinkingText = thinkingText
        self.thinkingSeconds = thinkingSeconds
        self.createdAt = createdAt
        self.orderIndex = orderIndex
        self.tokensPerSecond = tokensPerSecond
        self.promptTokens = promptTokens
        self.completionTokens = completionTokens
        self.cachedTokens = cachedTokens
        self.backendDevice = backendDevice
        self.activeKVFormat = activeKVFormat
        self.isVoiceOrigin = isVoiceOrigin
        self.modelId = modelId
        self.isError = isError
        self.conversation = conversation
    }

    public var role: MessageRole {
        MessageRole(rawValue: roleRaw) ?? .assistant
    }

    public func toChatTurn() -> ChatTurn {
        let stats: GenerationStats?
        if let tps = tokensPerSecond {
            stats = GenerationStats(
                promptTokens: promptTokens ?? 0,
                completionTokens: completionTokens ?? 0,
                cachedTokens: cachedTokens ?? 0,
                tokensPerSecond: tps,
                backendDevice: backendDevice ?? "Metal",
                activeKVFormat: activeKVFormat
            )
        } else {
            stats = nil
        }

        return ChatTurn(
            id: id,
            role: role,
            content: content,
            thinkingContent: thinkingText,
            thinkingDuration: thinkingSeconds,
            createdAt: createdAt,
            stats: stats,
            isVoiceOrigin: isVoiceOrigin,
            isStreaming: false,
            errorMessage: isError ? content : nil
        )
    }
}

/// Local-only SwiftData persistence model representing one remembered personal fact.
@Model
public final class UserMemoryEntity {
    @Attribute(.unique) public var id: UUID
    public var section: String
    public var fact: String
    public var createdAt: Date
    public var updatedAt: Date

    public init(
        id: UUID = UUID(),
        section: String,
        fact: String,
        createdAt: Date = Date(),
        updatedAt: Date = Date()
    ) {
        self.id = id
        self.section = UserMemoryFormatter.normalizeSection(section)
        self.fact = UserMemoryFormatter.normalizeFact(fact)
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }

    public func toItem() -> UserMemoryItem {
        UserMemoryItem(
            id: id,
            section: section,
            fact: fact,
            createdAt: createdAt,
            updatedAt: updatedAt
        )
    }
}

/// Factory for creating Salk's strictly local SwiftData `ModelContainer`.
///
/// Enforces `cloudKitDatabase: .none` on every configuration so no user prompt
/// or conversation history ever leaves the device.
public enum SalkModelContainerFactory {
    public static let storeName = "SalkLocalStore"

    public static func makeSchema() -> Schema {
        Schema([
            ConversationEntity.self,
            ChatMessageEntity.self,
            UserMemoryEntity.self,
        ])
    }

    public static func makeConfiguration(
        isStoredInMemoryOnly: Bool = false,
        storeURL: URL? = nil
    ) -> ModelConfiguration {
        let schema = makeSchema()
        if let storeURL, !isStoredInMemoryOnly {
            return ModelConfiguration(
                storeName,
                schema: schema,
                url: storeURL,
                allowsSave: true,
                cloudKitDatabase: .none
            )
        }
        return ModelConfiguration(
            storeName,
            schema: schema,
            isStoredInMemoryOnly: isStoredInMemoryOnly,
            allowsSave: true,
            cloudKitDatabase: .none
        )
    }

    public static func makeContainer(
        isStoredInMemoryOnly: Bool = false,
        storeURL: URL? = nil
    ) throws -> ModelContainer {
        let schema = makeSchema()
        let configuration = makeConfiguration(
            isStoredInMemoryOnly: isStoredInMemoryOnly,
            storeURL: storeURL
        )
        return try ModelContainer(for: schema, configurations: [configuration])
    }
}

/// Main-actor repository encapsulating local SwiftData CRUD operations for conversations.
@MainActor
public final class LocalConversationStore {
    public let container: ModelContainer
    public let context: ModelContext

    public init(container: ModelContainer) {
        self.container = container
        self.context = container.mainContext
    }

    public func fetchConversations(matching query: String = "") throws -> [ConversationEntity] {
        let descriptor = FetchDescriptor<ConversationEntity>(
            sortBy: [SortDescriptor(\ConversationEntity.updatedAt, order: .reverse)]
        )
        let all = try context.fetch(descriptor)
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return all }

        let lowered = trimmed.lowercased()
        return all.filter { conversation in
            if conversation.title.lowercased().contains(lowered) {
                return true
            }
            return conversation.messages.contains { message in
                message.content.lowercased().contains(lowered)
            }
        }
    }

    public func fetchConversation(id: UUID) throws -> ConversationEntity? {
        let descriptor = FetchDescriptor<ConversationEntity>(
            predicate: #Predicate<ConversationEntity> { $0.id == id }
        )
        return try context.fetch(descriptor).first
    }

    @discardableResult
    public func createConversation(
        title: String = "New Chat",
        modelId: String = ModelCatalog.defaultChatModel.id,
        systemPrompt: String = AppPreferences.defaultSystemPrompt
    ) throws -> ConversationEntity {
        let now = Date()
        let conversation = ConversationEntity(
            title: title,
            createdAt: now,
            updatedAt: now,
            modelId: modelId,
            systemPrompt: systemPrompt
        )
        context.insert(conversation)
        try context.save()
        return conversation
    }

    @discardableResult
    public func appendMessage(
        to conversation: ConversationEntity,
        id: UUID = UUID(),
        role: MessageRole,
        content: String,
        thinkingText: String? = nil,
        thinkingSeconds: Double? = nil,
        stats: GenerationStats? = nil,
        isVoiceOrigin: Bool = false,
        modelId: String? = nil,
        isError: Bool = false
    ) throws -> ChatMessageEntity {
        let nextOrder = (conversation.messages.map(\.orderIndex).max() ?? -1) + 1
        let now = Date()
        let message = ChatMessageEntity(
            id: id,
            roleRaw: role.rawValue,
            content: content,
            thinkingText: thinkingText,
            thinkingSeconds: thinkingSeconds,
            createdAt: now,
            orderIndex: nextOrder,
            tokensPerSecond: stats?.tokensPerSecond,
            promptTokens: stats?.promptTokens,
            completionTokens: stats?.completionTokens,
            cachedTokens: stats?.cachedTokens,
            backendDevice: stats?.backendDevice,
            activeKVFormat: stats?.activeKVFormat,
            isVoiceOrigin: isVoiceOrigin,
            modelId: modelId,
            isError: isError,
            conversation: nil
        )
        context.insert(message)
        message.conversation = conversation
        if !conversation.messages.contains(where: { $0.id == message.id }) {
            conversation.messages.append(message)
        }
        conversation.updatedAt = now
        try context.save()
        return message
    }

    public func removeMessages(withIDs ids: Set<UUID>, from conversation: ConversationEntity) throws {
        guard !ids.isEmpty else { return }
        let toRemove = conversation.messages.filter { ids.contains($0.id) }
        for message in toRemove {
            conversation.messages.removeAll { $0.id == message.id }
            context.delete(message)
        }
        conversation.updatedAt = Date()
        try context.save()
    }

    public func deleteConversation(_ conversation: ConversationEntity) throws -> UUID {
        let deletedId = conversation.id
        context.delete(conversation)
        try context.save()
        return deletedId
    }

    public func deleteAllConversations() throws -> [UUID] {
        let all = try fetchConversations()
        let ids = all.map(\.id)
        for conversation in all {
            context.delete(conversation)
        }
        try context.save()
        return ids
    }

    public func updateOrganization(
        conversation: ConversationEntity,
        projectName: String?,
        tagColor: ChatTagColor,
        tagIcon: ChatTagIcon
    ) throws {
        let cleanProject = projectName?
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
        let clipped = cleanProject.map { String($0.prefix(28)) }
        conversation.projectName = (clipped?.isEmpty == false) ? clipped : nil
        conversation.tagColorRaw = tagColor == .none ? nil : tagColor.rawValue
        conversation.tagIconRaw = tagIcon == .none ? nil : tagIcon.rawValue
        conversation.updatedAt = Date()
        try context.save()
    }

    // MARK: - Local Personal Memory (100% On-Device)

    public func fetchMemoryItems() throws -> [UserMemoryItem] {
        let descriptor = FetchDescriptor<UserMemoryEntity>(
            sortBy: [SortDescriptor(\UserMemoryEntity.updatedAt, order: .reverse)]
        )
        return try context.fetch(descriptor).map { $0.toItem() }
    }

    @discardableResult
    public func upsertMemoryItem(section: String, fact: String) throws -> SaveMemoryToolOutcome {
        let cleanSection = UserMemoryFormatter.normalizeSection(section)
        let cleanFact = UserMemoryFormatter.normalizeFact(fact)
        guard !cleanFact.isEmpty else {
            return .error("Fact must not be empty.")
        }

        let existing = try context.fetch(FetchDescriptor<UserMemoryEntity>())
        if let duplicate = existing.first(where: {
            $0.section.caseInsensitiveCompare(cleanSection) == .orderedSame &&
                $0.fact.caseInsensitiveCompare(cleanFact) == .orderedSame
        }) {
            duplicate.updatedAt = Date()
            try context.save()
            return .duplicate(section: duplicate.section, fact: duplicate.fact)
        }

        let entity = UserMemoryEntity(section: cleanSection, fact: cleanFact)
        context.insert(entity)
        try context.save()
        return .saved(section: cleanSection, fact: cleanFact)
    }

    public func deleteMemoryItem(id: UUID) throws {
        let descriptor = FetchDescriptor<UserMemoryEntity>(
            predicate: #Predicate<UserMemoryEntity> { $0.id == id }
        )
        if let match = try context.fetch(descriptor).first {
            context.delete(match)
            try context.save()
        }
    }

    public func deleteMemorySection(title: String) throws {
        let normalized = UserMemoryFormatter.normalizeSection(title)
        let all = try context.fetch(FetchDescriptor<UserMemoryEntity>())
        for item in all where item.section.caseInsensitiveCompare(normalized) == .orderedSame {
            context.delete(item)
        }
        try context.save()
    }

    public func deleteAllMemoryItems() throws {
        let all = try context.fetch(FetchDescriptor<UserMemoryEntity>())
        for item in all {
            context.delete(item)
        }
        try context.save()
    }

    public func save() throws {
        if context.hasChanges {
            try context.save()
        }
    }
}

/// On-device JSON preference storage backed by `UserDefaults` (strictly local, zero sync).
@MainActor
public final class SalkPreferencesStore {
    private static let storageKey = "com.binarybears.salk.preferences.v1"
    private let userDefaults: UserDefaults
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init(userDefaults: UserDefaults = .standard) {
        self.userDefaults = userDefaults
    }

    public func load() -> AppPreferences {
        guard let data = userDefaults.data(forKey: Self.storageKey),
              let decoded = try? decoder.decode(AppPreferences.self, from: data) else {
            return AppPreferences()
        }
        return decoded
    }

    public func save(_ preferences: AppPreferences) {
        guard let data = try? encoder.encode(preferences) else { return }
        userDefaults.set(data, forKey: Self.storageKey)
    }

    public func reset() {
        userDefaults.removeObject(forKey: Self.storageKey)
    }
}
