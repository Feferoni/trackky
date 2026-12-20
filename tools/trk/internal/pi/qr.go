package pi

import (
	"context"
	"errors"
	"fmt"
	"strconv"
	"strings"

	"trackky/tools/trk/internal/envfile"
	"trackky/tools/trk/internal/hint"
	"trackky/tools/trk/internal/qrterm"
	"trackky/tools/trk/internal/runner"
	"trackky/tools/trk/internal/setuplink"
)

// setupKeys are the only keys read for the setup link.
var setupKeys = []string{"TRACKKY_HOST", "API_TOKEN", "HTTPS_PORT", "TRACKKY_REMOTE_HOST"}

// SetupLink builds the phone setup link. See SetupLinkToken.
func (c *Config) SetupLink(ctx context.Context, envPath string) (string, error) {
	link, _, err := c.SetupLinkToken(ctx, envPath)
	return link, err
}

// SetupLinkToken builds the phone setup link and also returns the API token (for masking it in later commands).
// With envPath == "" the host, port and token come from the Pi's $PI_REPO/deploy/.env over ssh (the Pi is the source of
// truth); with a path they come from that local file, and nothing checks them against the Pi's. The root CA
// fingerprint always comes from the Pi like `pi ca`. The result contains the token; the caller decides where it goes.
func (c *Config) SetupLinkToken(ctx context.Context, envPath string) (link, token string, err error) {
	var m map[string]string
	src := envPath
	if envPath == "" {
		if err := c.validate(); err != nil {
			return "", "", err
		}
		src = c.SSH + ":" + c.stackDir() + "/.env"
		m, err = c.piEnv(ctx, src)
	} else {
		m, err = envfile.ParseFile(envPath)
		if err != nil {
			err = fmt.Errorf("cannot read %s: %w", envPath, err)
		}
	}
	if err != nil {
		return "", "", err
	}
	p := setuplink.Params{Host: m["TRACKKY_HOST"], Token: m["API_TOKEN"], Remote: m["TRACKKY_REMOTE_HOST"]}
	var missing []string
	for _, k := range []string{"TRACKKY_HOST", "API_TOKEN"} {
		if m[k] == "" {
			missing = append(missing, k)
		}
	}
	if len(missing) > 0 {
		if envPath != "" {
			return "", "", fmt.Errorf("%s has no %v. Add them to that file on the PC, or leave out --env-file to use the Pi's .env", src, missing)
		}
		return "", "", fmt.Errorf("%s has no %v. Set the Pi up (it creates the .env):\n%s", src, missing, hint.Format(c.pcLine("mise run pi:setup")))
	}
	if v := m["HTTPS_PORT"]; v != "" {
		n, err := strconv.Atoi(v)
		if err != nil {
			return "", "", errors.New("HTTPS_PORT in " + src + " is not a number")
		}
		p.Port = n
	}
	cert, err := c.rootCert(ctx)
	if err != nil {
		return "", "", err
	}
	p.CA = Fingerprint(cert)
	link, err = p.Link()
	return link, p.Token, err
}

// piEnv reads the setup keys from the Pi's .env over ssh. Nothing else in the file is printed or kept.
func (c *Config) piEnv(ctx context.Context, src string) (map[string]string, error) {
	res, err := c.ssh(ctx, fmt.Sprintf("grep -E '^(%s)=' %s/.env", strings.Join(setupKeys, "|"), c.stackDir()), nil)
	if err != nil {
		var ee *runner.ExitError
		if errors.As(err, &ee) && ee.Code == 1 && strings.TrimSpace(res.Stdout) == "" {
			// grep found none of the keys.
			return map[string]string{}, nil
		}
		return nil, fmt.Errorf("cannot read %s over ssh. If the Pi is not set up yet, run:\n%s\n%w", src, hint.Format(c.pcLine("mise run pi:setup")), err)
	}
	return envfile.Parse(strings.NewReader(res.Stdout)), nil
}

// QR prints the setup link as a QR code. The link itself is printed only with showLink.
func (c *Config) QR(ctx context.Context, envPath string, showLink bool) error {
	link, err := c.SetupLink(ctx, envPath)
	if err != nil {
		return err
	}
	art, err := qrterm.Render(link)
	if err != nil {
		return fmt.Errorf("cannot draw the QR code: %w", err)
	}
	fmt.Fprintln(c.Out, "Scan with the trackky app: Settings > Sync > Scan QR code.")
	fmt.Fprint(c.Out, art)
	fmt.Fprintln(c.Out, "The code holds the server address, the API token and the CA fingerprint: do not share a screenshot of it.")
	if showLink {
		fmt.Fprintln(c.Out, link)
	}
	return nil
}
