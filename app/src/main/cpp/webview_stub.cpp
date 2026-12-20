// wclap-bridge's window library has no Android backend. This reports "no window available";
// plugin screens will use an Android WebView instead.
#include "webview-gui/webview-gui.h"

namespace webview_gui {

bool WebviewGui::supports(Platform) { return false; }
WebviewGui *WebviewGui::create(Platform, const std::string &) { return nullptr; }
WebviewGui *WebviewGui::create(Platform, const std::string &, const std::string &) { return nullptr; }
WebviewGui *WebviewGui::create(Platform, const std::string &, ResourceGetter) { return nullptr; }
WebviewGui::~WebviewGui() {}
void WebviewGui::attach(void *) {}
void WebviewGui::send(const unsigned char *, size_t) {}
void WebviewGui::setSize(double, double) {}
void WebviewGui::setVisible(bool) {}

}  // namespace webview_gui
