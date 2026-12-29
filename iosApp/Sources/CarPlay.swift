// iosApp/Sources/CarPlay.swift
//
// The library on a car's screen: the same tree Android Auto shows (BrowseTree.kt), in CarPlay's own lists. iOS makes
// this scene only for an app signed with the CarPlay audio entitlement (see project.yml). Not tried in a car.

import CarPlay
import RustifyKit
import UIKit

final class CarPlayScene: UIResponder, CPTemplateApplicationSceneDelegate {
    private var car: CPInterfaceController?

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect interfaceController: CPInterfaceController) {
        car = interfaceController
        let root = CPListTemplate(title: "Rustify", sections: [])
        interfaceController.setRootTemplate(root, animated: false, completion: nil)
        fill(root, with: "root")
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        car = nil
    }

    private func fill(_ list: CPListTemplate, with id: String) {
        Task { @MainActor [weak self] in
            guard let nodes = try? await IosCar.shared.children(id: id) else {
                list.emptyViewTitleVariants = [String(localized: "Open Rustify on the phone")]
                return
            }
            // The car says how many it takes while moving.
            let shown = nodes.prefix(Int(CPListTemplate.maximumItemCount))
            list.updateSections([CPListSection(items: shown.map { self?.item($0) ?? CPListItem(text: $0.title, detailText: nil) })])
        }
    }

    private func item(_ node: BrowseTree.Node) -> CPListItem {
        let item = CPListItem(text: node.title, detailText: node.subtitle.isEmpty ? nil : node.subtitle)
        item.accessoryType = node.browsable ? .disclosureIndicator : .none
        item.handler = { [weak self] _, done in
            self?.chosen(node)
            done()
        }
        if let address = node.imageUrl, let url = URL(string: address) {
            Task { @MainActor in
                if let (data, _) = try? await IosProxy.shared.session().data(from: url), let image = UIImage(data: data) { item.setImage(image) }
            }
        }
        return item
    }

    private func chosen(_ node: BrowseTree.Node) {
        guard let car else { return }
        if node.browsable {
            let list = CPListTemplate(title: node.title, sections: [])
            car.pushTemplate(list, animated: true, completion: nil)
            fill(list, with: node.id)
        } else {
            IosCar.shared.play(id: node.id)
            // Already on top when a song was chosen from it.
            if car.topTemplate !== CPNowPlayingTemplate.shared { car.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil) }
        }
    }
}
