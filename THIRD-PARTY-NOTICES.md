# Third-party software

The native libraries built by the `ngtcp2` module are linked with the
following. Their licences apply to those parts, and their notices must be
kept when the libraries are redistributed.

## OpenSSL

https://www.openssl.org — Apache License, Version 2.0, the same licence as
this project; see [LICENSE](LICENSE).

Copyright 1995-2026 The OpenSSL Project Authors. All Rights Reserved. Some of
its source files carry further copyright notices of their own; see the
OpenSSL source distribution.

## ngtcp2

https://github.com/ngtcp2/ngtcp2 — MIT License:

```
The MIT License

Copyright (c) 2016 ngtcp2 contributors

Permission is hereby granted, free of charge, to any person obtaining
a copy of this software and associated documentation files (the
"Software"), to deal in the Software without restriction, including
without limitation the rights to use, copy, modify, merge, publish,
distribute, sublicense, and/or sell copies of the Software, and to
permit persons to whom the Software is furnished to do so, subject to
the following conditions:

The above copyright notice and this permission notice shall be
included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```

# Dependencies

These are not included in this project's artifacts, but are used by them:
libGDX and gdx-jnigen (Apache License 2.0), Netty (Apache License 2.0, `netty`
module only), and TeaVM (Apache License 2.0, `teavm` module only).
