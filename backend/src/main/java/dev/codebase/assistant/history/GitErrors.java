package dev.codebase.assistant.history;

import dev.codebase.assistant.history.GitRepositories.NoHistoryException;
import dev.codebase.assistant.history.GitRepositories.UnknownRefException;
import org.eclipse.jgit.api.errors.GitAPIException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** What the requests that read the Git history answer when it cannot be read. */
@RestControllerAdvice
public class GitErrors {

	/** A folder without Git: 409, the request cannot work for this source. */
	@ExceptionHandler(NoHistoryException.class)
	ProblemDetail noHistory(NoHistoryException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(UnknownRefException.class)
	ProblemDetail unknownRef(UnknownRefException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	/** Cloning or fetching failed: the host is unreachable or refuses. */
	@ExceptionHandler(GitAPIException.class)
	ProblemDetail gitFailed(GitAPIException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
				"Could not read the Git history: " + ex.getMessage());
	}

}
