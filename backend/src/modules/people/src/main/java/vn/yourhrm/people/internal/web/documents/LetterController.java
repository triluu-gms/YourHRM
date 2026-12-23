package vn.yourhrm.people.internal.web.documents;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.documents.LetterService;
import vn.yourhrm.people.internal.application.documents.LetterService.LetterView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** HR letters on request (BR-PPL-132), Dev2 ppl-p2: ESS requests and HR issue / review. */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class LetterController {

    private final LetterService letters;

    LetterController(LetterService letters) {
        this.letters = letters;
    }

    record LetterBody(UUID employmentId, @NotBlank String letterType, String language,
            @Size(max = 500) String purpose, @Size(max = 500) String addressee, Integer incomeMonths) {

        LetterService.LetterRequest toRequest() {
            return new LetterService.LetterRequest(employmentId, letterType, language, purpose, addressee,
                    incomeMonths);
        }
    }

    @GetMapping("/me/letters")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<LetterView> mine() {
        return letters.mine();
    }

    @PostMapping("/me/letters")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public LetterView request(@Valid @RequestBody LetterBody b) {
        return letters.request(b.toRequest());
    }

    @PostMapping("/me/letters/{id}/cancel")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public LetterView cancel(@PathVariable UUID id) {
        return letters.cancelMine(id);
    }

    @GetMapping("/me/letters/{id}/link")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public Documents.DownloadLink myLink(@PathVariable UUID id) {
        return letters.myLink(id);
    }

    @GetMapping("/letters")
    @RequiresPermission(PeoplePermissions.LETTER_VIEW)
    public List<LetterView> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID personId) {
        return letters.list(status, personId);
    }

    @PostMapping("/letters")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.LETTER_ISSUE)
    public LetterView issue(@Valid @RequestBody LetterBody b) {
        return letters.issue(b.toRequest());
    }

    @PostMapping("/letters/{id}/retry")
    @RequiresPermission(PeoplePermissions.LETTER_ISSUE)
    public LetterView retry(@PathVariable UUID id) {
        return letters.retry(id);
    }

    @GetMapping("/letters/{id}/link")
    @RequiresPermission(PeoplePermissions.LETTER_VIEW)
    public Documents.DownloadLink link(@PathVariable UUID id) {
        return letters.link(id);
    }
}
