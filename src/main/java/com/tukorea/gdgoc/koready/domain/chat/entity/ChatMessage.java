package com.tukorea.gdgoc.koready.domain.chat.entity;

import com.tukorea.gdgoc.koready.domain.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.type.SqlTypes;

/**
 * 챗봇 질문 하나와 그 답. 같은 대화는 {@code conversationId}가 같다. 답을 주지 못한 질문은 남기지 않는다.
 */
@Entity
@Table(name = "chat_messages",
		indexes = @Index(name = "ix_chat_messages_user_id_conversation_id", columnList = "user_id, conversation_id, id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChatMessage {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false, foreignKey = @ForeignKey(name = "fk_chat_messages_user_id"))
	@OnDelete(action = OnDeleteAction.CASCADE)
	private User user;

	@Column(nullable = false)
	private UUID conversationId;

	@Column(nullable = false, length = 500)
	private String question;

	@Column(nullable = false, columnDefinition = "text")
	private String reply;

	/** 카드로 보여 준 장소. 이어지는 질문의 "거기"를 찾는 데 쓴다 */
	@JdbcTypeCode(SqlTypes.ARRAY)
	@Column(nullable = false)
	private List<Long> placeIds;

	@CreationTimestamp
	@Column(nullable = false)
	private Instant createdAt;

	public ChatMessage(User user, UUID conversationId, String question, String reply, List<Long> placeIds) {
		this.user = user;
		this.conversationId = conversationId;
		this.question = question;
		this.reply = reply;
		this.placeIds = placeIds;
	}
}
