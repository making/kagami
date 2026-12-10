package am.ik.kagami.publish.web;

import am.ik.kagami.publish.PublishStatusService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the read-only publisher status page and its auto-refreshing htmx fragment.
 */
@Controller
public class PublisherAdminController {

	private final PublishStatusService statusService;

	public PublisherAdminController(PublishStatusService statusService) {
		this.statusService = statusService;
	}

	/**
	 * The publisher status page.
	 * @param model the view model
	 * @return the page template
	 */
	@GetMapping("/admin/publisher")
	public String page(Model model) {
		return view(model, "pages/publisher-admin");
	}

	/**
	 * The auto-refreshing publisher status fragment.
	 * @param model the view model
	 * @return the fragment template
	 */
	@GetMapping("/app/admin/publisher")
	public String fragment(Model model) {
		return view(model, "fragments/publisher-status");
	}

	private String view(Model model, String template) {
		model.addAttribute("title", "Publisher Status");
		model.addAttribute("status", this.statusService.status());
		return template;
	}

}
