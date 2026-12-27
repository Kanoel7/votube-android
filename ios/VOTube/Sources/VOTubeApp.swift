import SwiftUI
import WebKit
import AVFoundation

@main struct VOTubeApp: App {
    @StateObject private var browser = Browser()
    @State private var settings = false
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            ZStack(alignment: .bottomTrailing) {
                Player(web: browser.web)
                if let message = browser.banner {
                    Text(message).font(.callout).padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
                        .frame(maxWidth: .infinity).padding(.bottom, 76)
                }
                Button { settings = true } label: {
                    Label("VOT", systemImage: "waveform").font(.headline)
                        .padding(.horizontal, 18).frame(height: 48)
                        .background(.ultraThickMaterial, in: Capsule())
                        .overlay(Capsule().stroke(.white.opacity(0.18)))
                }.accessibilityLabel("Настройки VOT").tint(.white).shadow(radius: 8).padding()
            }
            .background(Color.black.ignoresSafeArea())
            .preferredColorScheme(.dark)
            .sheet(isPresented: $settings) { SettingsView(browser: browser) }
            .onAppear {
                #if targetEnvironment(simulator)
                settings = ProcessInfo.processInfo.arguments.contains("--smoke")
                #endif
                try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
            }
            .onChange(of: phase) { _, state in
                if state == .background && !browser.setting("votube_background", true).wrappedValue {
                    browser.web.pauseAllMediaPlayback(completionHandler: nil)
                }
            }
        }
    }
}

private struct Player: UIViewRepresentable {
    let web: WKWebView
    func makeUIView(context: Context) -> WKWebView { web }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

private struct SettingsView: View {
    @ObservedObject var browser: Browser
    @Environment(\.dismiss) var dismiss
    @State private var copied = false
    let categories: [(String,String,Color)] = [
        ("sponsor","Спонсор",.green), ("selfpromo","Самореклама",.yellow),
        ("interaction","Подписка и лайки",.purple), ("intro","Вступление",.cyan), ("outro","Завершение",.blue)
    ]
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        Button { browser.web.goBack(); dismiss() } label: { Label("Назад",systemImage:"chevron.left") }
                            .disabled(!browser.web.canGoBack)
                        Spacer()
                        Button { browser.home(); dismiss() } label: { Label("Главная",systemImage:"house") }
                        Spacer()
                        Button { browser.web.reload(); dismiss() } label: { Label("Обновить",systemImage:"arrow.clockwise") }
                    }.buttonStyle(.borderless).labelStyle(.iconOnly).font(.title3).padding(.vertical, 6)
                }
                Section {
                    Picker("Язык озвучки", selection: browser.setting("responseLanguage", "ru")) {
                        ForEach(["ru", "en", "uk", "de", "fr", "it", "es", "zh", "ja", "ko", "pt"], id: \.self) {
                            Text(Locale(identifier: "ru").localizedString(forLanguageCode: $0)?.capitalized ?? $0).tag($0)
                        }
                    }
                    Toggle("Автоперевод", isOn: browser.setting("autoTranslate", false))
                    Toggle("Умное приглушение", isOn: browser.setting("enabledSmartDucking", true))
                    volume("Перевод", "defaultVolume", 100)
                    volume("Оригинал", "autoVolume", 15)
                } header: { Label("Озвучка", systemImage: "waveform") }
                  footer: { Text("Для текущего видео откройте ⋮ на плеере. Новые значения по умолчанию применяются после перезагрузки страницы. При переводе данные видео передаются сервису Яндекса.") }
                Section {
                    Toggle("Метки SponsorBlock", isOn: browser.setting("votube_sb_enabled", false))
                    if browser.setting("votube_sb_enabled", false).wrappedValue {
                        Toggle("Пропускать отмеченные фрагменты", isOn: browser.setting("votube_sb_auto_skip", false))
                        ForEach(categories, id: \.0) { item in
                            Toggle(isOn: browser.setting("votube_sb_cat_" + item.0, true)) {
                                Label { Text(item.1) } icon: { Circle().fill(item.2).frame(width: 11) }
                            }
                        }
                    }
                    Toggle("Подсветить кнопку «Пропустить»", isOn: browser.setting("votube_highlight_skip", false))
                } header: { Label("Фрагменты и реклама", systemImage: "timeline.selection") }
                  footer: {
                    Text("Метки от [сообщества SponsorBlock](https://sponsor.ajay.app/database) · [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). Сервис получает префикс хеша ID видео. Рекламу YouTube можно пропустить вручную, когда появится кнопка.")
                }
                Section {
                    Toggle("Разрешить фоновый звук", isOn: browser.setting("votube_background", true))
                } footer: { Text("Воспроизведение в фоне и в отдельном окне зависит от YouTube и iPadOS.") }
                Section {
                    if let update = browser.update {
                        Label("Доступна версия \(update)", systemImage: "arrow.down.circle.fill").foregroundStyle(.tint)
                    }
                    Button(copied ? "Ссылка скопирована" : "Скопировать источник SideStore / AltStore") {
                        UIPasteboard.general.string = Browser.source
                        copied = true
                    }
                    Link("Открыть последний релиз", destination: URL(string: "https://github.com/Kanoel7/votube-android/releases/latest")!)
                } header: { Text("Обновления") }
                  footer: { Text("Добавьте источник в SideStore или AltStore Classic. Установкой обновлений и подписью управляет выбранное приложение.\nVOT 1.12.10 · ilyhalight · MIT") }
            }
            .navigationTitle("VOTube " + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""))
            .toolbar { Button("Готово") { dismiss() } }
        }
        .presentationDragIndicator(.visible)
        .tint(Color(red: 1, green: 0.39, blue: 0.34))
    }

    private func volume(_ title: String, _ key: String, _ fallback: Int) -> some View {
        let value = browser.setting(key, fallback)
        return VStack {
            HStack { Text(title); Spacer(); Text("\(value.wrappedValue)%").monospacedDigit().foregroundStyle(.secondary) }
            Slider(value: Binding(get: { Double(value.wrappedValue) }, set: { value.wrappedValue = Int($0) }),
                   in: 0...100, step: 1).accessibilityLabel(title)
        }
    }
}
