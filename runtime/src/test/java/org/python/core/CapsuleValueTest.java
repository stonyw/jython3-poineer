package org.python.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * The capsule value {@code types.CapsuleType} names.
 *
 * <p>This runtime has no C extensions, so the one capsule a program can see is
 * {@code _datetime.datetime_CAPI}; its type, name and display are what remain observable. The type
 * still refuses construction the way CPython's does, because a capsule is made by the module that owns
 * the interface rather than by calling a class.
 */
class CapsuleValueTest {

    @Test
    void aCapsuleCarriesItsNameAndPrintsItWithTheAddress() {
        PyCapsule capsule = new PyCapsule("datetime.datetime_CAPI", new Object());

        assertThat(capsule.getType()).isSameAs(PyType.CAPSULE);
        assertThat(capsule.name()).isEqualTo("datetime.datetime_CAPI");
        assertThat(capsule.repr())
                .matches("<capsule object \"datetime\\.datetime_CAPI\" at 0x[0-9a-f]+>");
        assertThat(capsule.str()).isEqualTo(capsule.repr());
        assertThat(capsule.hash()).isEqualTo(capsule.identityHash());
    }

    @Test
    void theTypeRefusesToBuildOne() {
        assertThatThrownBy(() -> PyType.CAPSULE.call(new PyObject[0], null))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.getMessage())
                                .isEqualTo("TypeError: cannot create 'PyCapsule' instances"));
    }
}
