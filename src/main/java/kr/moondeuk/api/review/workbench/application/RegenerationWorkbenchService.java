package kr.moondeuk.api.review.workbench.application;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.review.workbench.api.dto.RegenFolderResponse;
import kr.moondeuk.api.shared.config.DevApi;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 재생성 워크벤치 조회 — 운영 QuizResponse 에는 없는 topic/concept 를 dev 전용으로만 노출한다(DEV-634)
@Service
@DevApi
@RequiredArgsConstructor
public class RegenerationWorkbenchService {

	private final QuizFolderRepository quizFolderRepository;
	private final FolderReportRepository folderReportRepository;
	private final TopicRepository topicRepository;
	private final ConceptRepository conceptRepository;

	@Transactional(readOnly = true)
	public RegenFolderResponse folder(String memberId, String folderId) {
		QuizFolder folder = quizFolderRepository.findById(folderId)
				.orElseThrow(() -> new QuizFolderNotFoundException(folderId));
		if (!folder.isOwnedBy(memberId)) {
			throw new QuizFolderAccessDeniedException();
		}

		// 주제는 파일·seq(청크 순) 정렬로 온다 — 문항도 주제 순 → 개념 순 → 원래 순서로 세워 표가 청크 순서를 따르게 한다
		List<Topic> topics = topicRepository.findAllByFolderId(folderId);
		Map<String, String> topicTitles = topics.stream()
				.collect(Collectors.toMap(Topic::getId, Topic::getTitle, (a, b) -> a));
		Map<String, Integer> topicOrder = new HashMap<>();
		topics.forEach(topic -> topicOrder.putIfAbsent(topic.getId(), topicOrder.size()));
		List<Concept> concepts = conceptRepository.findAllByTopicIdIn(topics.stream().map(Topic::getId).toList());
		Map<String, String> conceptNames = concepts.stream()
				.collect(Collectors.toMap(Concept::getId, Concept::getName, (a, b) -> a));
		Map<String, Integer> conceptOrder = new HashMap<>();
		concepts.forEach(concept -> conceptOrder.putIfAbsent(concept.getId(), conceptOrder.size()));

		Comparator<Quiz> byChunk = Comparator
				.comparingInt((Quiz quiz) -> topicOrder.getOrDefault(quiz.getTopicId(), Integer.MAX_VALUE))
				.thenComparingInt(quiz -> conceptOrder.getOrDefault(quiz.getConceptId(), Integer.MAX_VALUE));
		List<RegenFolderResponse.QuizItem> quizzes = folder.getQuizzes().stream()
				.sorted(byChunk)
				.map(quiz -> new RegenFolderResponse.QuizItem(quiz.getId(), quiz.getQuestion(), quiz.getChoices(),
						quiz.getAnswer(), quiz.getTopicId(), lookup(topicTitles, quiz.getTopicId()),
						quiz.getConceptId(), lookup(conceptNames, quiz.getConceptId())))
				.toList();

		QuizFolderRepository.RegenerationState state = quizFolderRepository.regenerationState(folderId);
		RegenFolderResponse.InProgressCycle inProgress = folderReportRepository.findInProgress(folderId)
				.map(report -> new RegenFolderResponse.InProgressCycle(report.getCycleNo(), report.getPeriodStart()))
				.orElse(null);
		RegenFolderResponse.Folder summary = new RegenFolderResponse.Folder(folder.getId(), folder.getName(),
				state.regeneratedAt(), state.activeJobId(), inProgress);
		return new RegenFolderResponse(summary, quizzes);
	}

	private static String lookup(Map<String, String> names, String id) {
		return id == null ? null : names.get(id);
	}
}
