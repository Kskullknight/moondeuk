package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.domain.LoginProvider;

public interface IdTokenVerifier {

    LoginProvider provider();

    VerifiedIdToken verify(String idToken);
}
