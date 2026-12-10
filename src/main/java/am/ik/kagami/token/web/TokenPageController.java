package am.ik.kagami.token.web;

import am.ik.kagami.rbac.RbacBuiltins;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import am.ik.kagami.KagamiProperties;
import am.ik.kagami.buildconfig.ConfigExampleCatalog;
import am.ik.kagami.buildconfig.ConfigExampleCatalog.Catalog;
import am.ik.kagami.buildconfig.ConfigExampleCatalog.Selection;
import am.ik.kagami.repository.RepositoryService;
import am.ik.kagami.repository.RepositoryService.RepositorySummary;
import am.ik.kagami.rbac.RbacService;
import am.ik.kagami.support.Durations;
import am.ik.kagami.token.TokenIssuer;
import am.ik.kagami.token.TokenIssuer.TokenRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Serves the token generation page and the htmx fragments for generating a token from the
 * web UI. The machine-facing endpoint remains {@link TokenController}.
 */
@Controller
public class TokenPageController {

	private final RepositoryService repositoryService;

	private final TokenIssuer tokenIssuer;

	private final KagamiProperties properties;

	private final RbacService rbacService;

	public TokenPageController(RepositoryService repositoryService, TokenIssuer tokenIssuer,
			KagamiProperties properties, RbacService rbacService) {
		this.repositoryService = repositoryService;
		this.tokenIssuer = tokenIssuer;
		this.properties = properties;
		this.rbacService = rbacService;
	}

	@GetMapping("/token")
	public String page(Authentication authentication, Model model) {
		model.addAttribute("title", "Generate Access Token");
		model.addAttribute("userName", authentication.getName());
		model.addAttribute("defaultJwtKey", this.properties.jwt().defaultKeys());
		addRepositoryModel(model);
		addScopeModel(model, authentication);
		model.addAttribute("error", null);
		model.addAttribute("hasError", false);
		return "pages/token";
	}

	/**
	 * Fragment: a fresh token form, used by "Generate Another Token" to reset the flow.
	 */
	@GetMapping("/app/token/form")
	public String form(Authentication authentication, Model model) {
		addRepositoryModel(model);
		addScopeModel(model, authentication);
		model.addAttribute("error", null);
		model.addAttribute("hasError", false);
		return "fragments/token-form";
	}

	/**
	 * The scope checkboxes the principal may actually issue: scopes above the cap are
	 * hidden from the form.
	 */
	private void addScopeModel(Model model, Authentication authentication) {
		Set<String> issuable = this.rbacService.issuableScopes(authentication);
		model.addAttribute("canRead", issuable.contains(RbacBuiltins.READ_AUTHORITY));
		model.addAttribute("canDelete", issuable.contains(RbacBuiltins.DELETE_AUTHORITY));
		model.addAttribute("canAdmin", issuable.contains(RbacBuiltins.ADMIN_AUTHORITY));
		model.addAttribute("canPublish", issuable.contains(RbacBuiltins.PUBLISH_AUTHORITY));
	}

	/**
	 * Fragment: generate a token from the web UI form. Returns the token result panel on
	 * success, or the form with a validation error with status 422.
	 */
	@PostMapping("/app/token")
	public Object generate(@RequestParam(defaultValue = "") List<String> repositories,
			@RequestParam(defaultValue = "") Set<String> scope,
			@RequestParam(defaultValue = "") List<String> namespaces,
			@RequestParam(name = "duration", defaultValue = "6") long duration,
			@RequestParam(name = "unit", defaultValue = "months") String unit, Authentication authentication,
			UriComponentsBuilder builder, Model model) {
		if (authentication instanceof JwtAuthenticationToken) {
			ModelAndView forbidden = new ModelAndView("pages/error");
			forbidden.setStatus(HttpStatus.FORBIDDEN);
			forbidden.addObject("title", "Forbidden");
			forbidden.addObject("userName", authentication.getName());
			forbidden.addObject("statusCode", HttpStatus.FORBIDDEN.value());
			forbidden.addObject("statusText", HttpStatus.FORBIDDEN.getReasonPhrase());
			forbidden.addObject("message", "JWTs cannot issue tokens");
			return forbidden;
		}
		if (repositories.isEmpty() || scope.isEmpty()) {
			return formWithError(model, "Please select at least one repository and one scope.");
		}
		if (!this.rbacService.issuableScopes(authentication).containsAll(scope)) {
			return formWithError(model, "You are not allowed to issue tokens with the selected scopes.");
		}
		Duration validity;
		try {
			validity = switch (unit) {
				case "days" -> Durations.days(duration, TokenIssuer.MAX_VALIDITY_HOURS / 24, "Duration");
				case "months" -> Durations.months(duration, TokenIssuer.MAX_VALIDITY_HOURS / (24 * 30), "Duration");
				default -> Durations.hours(duration, TokenIssuer.MAX_VALIDITY_HOURS, "Duration");
			};
		}
		catch (IllegalArgumentException e) {
			return formWithError(model, Objects.requireNonNullElse(e.getMessage(), "Invalid duration."));
		}
		String token;
		try {
			token = this.tokenIssuer.issue(TokenRequest.builder()
				.issuer(builder.path("").build().toString())
				.validity(validity)
				.repositories(repositories)
				.scope(scope)
				.namespaces(namespaces)
				.userName(authentication.getName())
				.build());
		}
		catch (IllegalArgumentException e) {
			return formWithError(model, Objects.requireNonNullElse(e.getMessage(), "Invalid namespace."));
		}
		model.addAttribute("token", token);
		model.addAttribute("panesId", "token-result-panes");
		Catalog catalog = ConfigExampleCatalog.build(selectedRepositories(repositories), token,
				builder.path("").build().toString());
		model.addAttribute("hasAuthTabs", catalog.authTabs());
		model.addAttribute("toolTabs", catalog.toolTabs());
		model.addAttribute("configs", catalog.panes());
		return "fragments/token-result";
	}

	/**
	 * Filters the selected repositories to the configured ones, in the priority order of
	 * {@link RepositoryService#getRepositories()}.
	 */
	private List<Selection> selectedRepositories(List<String> repositoryIds) {
		Set<String> selected = Set.copyOf(repositoryIds);
		return this.repositoryService.getRepositories()
			.stream()
			.filter(repository -> selected.contains(repository.id()))
			.<Selection>map(repository -> ConfigExampleCatalog.selection(repository.id(), repository.format(),
					repository.isPrivate()))
			.toList();
	}

	private ModelAndView formWithError(Model model, String message) {
		addRepositoryModel(model);
		model.addAttribute("error", message);
		model.addAttribute("hasError", true);
		ModelAndView modelAndView = new ModelAndView("fragments/token-form");
		modelAndView.setStatus(HttpStatus.UNPROCESSABLE_ENTITY);
		return modelAndView;
	}

	private void addRepositoryModel(Model model) {
		model.addAttribute("repositories",
				this.repositoryService.getRepositories()
					.stream()
					.<RepositoryCheckbox>map(repo -> new RepositoryCheckbox(repo.id(), repo.url(), repo.isPrivate(),
							ConfigExampleCatalog.formatLabel(repo.format())))
					.toList());
	}

	/**
	 * One repository checkbox on the token form.
	 */
	record RepositoryCheckbox(String id, String url, boolean isPrivate, String formatLabel) {
	}

}
